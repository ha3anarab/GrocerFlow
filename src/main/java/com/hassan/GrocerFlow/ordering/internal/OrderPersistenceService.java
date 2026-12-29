package com.hassan.GrocerFlow.ordering.internal;

import com.hassan.GrocerFlow.catalog.CatalogApi;
import com.hassan.GrocerFlow.catalog.ProductSummary;
import com.hassan.GrocerFlow.identity.AuthenticatedUser;
import com.hassan.GrocerFlow.inventory.InventoryApi;
import com.hassan.GrocerFlow.inventory.ReservationDelta;
import com.hassan.GrocerFlow.inventory.ReservationLine;
import com.hassan.GrocerFlow.shared.BadRequestException;
import com.hassan.GrocerFlow.shared.ConflictException;
import com.hassan.GrocerFlow.shared.ForbiddenException;
import com.hassan.GrocerFlow.shared.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

@Service
@Transactional(readOnly = true)
class OrderPersistenceService {

    private final CartRepository cartRepository;
    private final OrderRepository orderRepository;
    private final OrderStatusHistoryRepository historyRepository;
    private final CatalogApi catalogApi;
    private final InventoryApi inventoryApi;

    OrderPersistenceService(
        CartRepository cartRepository,
        OrderRepository orderRepository,
        OrderStatusHistoryRepository historyRepository,
        CatalogApi catalogApi,
        InventoryApi inventoryApi
    ) {
        this.cartRepository = cartRepository;
        this.orderRepository = orderRepository;
        this.historyRepository = historyRepository;
        this.catalogApi = catalogApi;
        this.inventoryApi = inventoryApi;
    }

    Optional<OrderResponse> findByIdempotencyKey(String idempotencyKey) {
        return orderRepository.findByIdempotencyKeyWithItems(idempotencyKey)
            .map(order -> {
                List<OrderStatusHistory> history = historyRepository.findByOrderIdOrderByOccurredAtAscIdAsc(order.getId());
                return OrderResponse.from(order, history);
            });
    }

    @Transactional
    PlaceOrderResult createOrderFromCart(UUID cartId, String idempotencyKey, AuthenticatedUser currentUser) {
        Cart cart = cartRepository.findByIdForUpdate(cartId)
            .orElseThrow(() -> new ResourceNotFoundException("Cart not found: " + cartId));

        if (!Objects.equals(cart.getCustomerId(), currentUser.id())) {
            throw new ForbiddenException("You do not have access to this cart");
        }

        Optional<OrderResponse> existingAfterLock = findByIdempotencyKey(idempotencyKey);
        if (existingAfterLock.isPresent()) {
            if (!Objects.equals(existingAfterLock.get().customerId(), currentUser.id())) {
                throw new ConflictException("Idempotency key conflicts with an existing order");
            }
            return new PlaceOrderResult(existingAfterLock.get(), false);
        }

        if (cart.getItems().isEmpty()) {
            throw new BadRequestException("Cannot place an order from an empty cart");
        }

        List<CartItem> sortedItems = cart.getItems().stream()
            .sorted(Comparator.comparing(CartItem::getProductId))
            .toList();

        List<Long> productIds = sortedItems.stream()
            .map(CartItem::getProductId)
            .toList();

        Map<Long, ProductSummary> productsById = catalogApi.findProductsByIds(productIds);

        List<Order.OrderLineSpec> lines = sortedItems.stream()
            .map(item -> {
                ProductSummary product = productsById.get(item.getProductId());
                if (product == null) {
                    throw new ResourceNotFoundException("Product not found: " + item.getProductId());
                }
                if (!product.active()) {
                    throw new ConflictException("Product is inactive and cannot be ordered: " + item.getProductId());
                }
                return new Order.OrderLineSpec(product.id(), item.getQuantity(), product.unitPrice());
            })
            .toList();

        Order order = Order.createPending(idempotencyKey, currentUser.id(), lines, OrderActor.of(currentUser));
        Order saved = orderRepository.saveAndFlush(order);

        List<ReservationLine> reservationLines = lines.stream()
            .map(line -> new ReservationLine(line.productId(), line.quantity()))
            .toList();
        inventoryApi.reserveForOrder(saved.getId(), reservationLines);

        saved.confirm(Instant.now(), OrderActor.system());
        saved = orderRepository.saveAndFlush(saved);

        cart.clearItems();

        return new PlaceOrderResult(OrderResponse.from(saved, saved.getStatusHistory()), true);
    }

    @Transactional
    OrderResponse cancelOrder(UUID orderId, String reason, AuthenticatedUser currentUser) {
        Order order = orderRepository.findByIdForUpdate(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));
        assertOrderAccess(order, currentUser);

        order.cancel(reason, OrderActor.of(currentUser));
        inventoryApi.releaseForOrder(order.getId(), "CANCEL:" + order.getId());

        Order saved = orderRepository.saveAndFlush(order);
        List<OrderStatusHistory> history = historyRepository.findByOrderIdOrderByOccurredAtAscIdAsc(saved.getId());
        return OrderResponse.from(saved, history);
    }

    @Transactional
    OrderResponse modifyOrderItems(
        UUID orderId,
        Long expectedVersion,
        ModifyOrderItemsRequest request,
        AuthenticatedUser currentUser
    ) {
        Map<Long, Integer> requestedByProductId = new LinkedHashMap<>();
        for (OrderItemPatch patch : request.items()) {
            if (requestedByProductId.put(patch.productId(), patch.quantity()) != null) {
                throw new BadRequestException("Duplicate productId in order modification request: " + patch.productId());
            }
        }

        Order order = orderRepository.findByIdForUpdate(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));
        assertOrderAccess(order, currentUser);
        order.assertModifiable();

        if (!Objects.equals(order.getVersion(), expectedVersion)) {
            throw new ConflictException(
                "Order version conflict: expected " + expectedVersion
                    + " but current version is " + order.getVersion()
            );
        }

        Map<Long, OrderItem> currentItemsByProductId = new LinkedHashMap<>();
        Map<Long, Integer> desiredQtyByProductId = new LinkedHashMap<>();
        for (OrderItem item : order.getItems()) {
            currentItemsByProductId.put(item.getProductId(), item);
            desiredQtyByProductId.put(item.getProductId(), item.getQuantity());
        }

        for (Map.Entry<Long, Integer> entry : requestedByProductId.entrySet()) {
            if (entry.getValue() == 0) {
                desiredQtyByProductId.remove(entry.getKey());
            } else {
                desiredQtyByProductId.put(entry.getKey(), entry.getValue());
            }
        }

        if (desiredQtyByProductId.isEmpty()) {
            throw new BadRequestException(
                "Order must contain at least one item; use POST /api/v1/orders/" + orderId + "/cancel to cancel the order"
            );
        }

        TreeSet<Long> allProductIds = new TreeSet<>(currentItemsByProductId.keySet());
        allProductIds.addAll(desiredQtyByProductId.keySet());

        List<ReservationDelta> deltas = new ArrayList<>();
        List<Long> positiveDeltaProductIds = new ArrayList<>();
        for (Long productId : allProductIds) {
            OrderItem existing = currentItemsByProductId.get(productId);
            int oldQty = (existing != null) ? existing.getQuantity() : 0;
            int newQty = desiredQtyByProductId.getOrDefault(productId, 0);
            int delta = newQty - oldQty;
            if (delta != 0) {
                deltas.add(new ReservationDelta(productId, delta));
                if (delta > 0) {
                    positiveDeltaProductIds.add(productId);
                }
            }
        }

        if (deltas.isEmpty()) {
            List<OrderStatusHistory> history = historyRepository.findByOrderIdOrderByOccurredAtAscIdAsc(order.getId());
            return OrderResponse.from(order, history);
        }

        Map<Long, ProductSummary> liveProductsById = positiveDeltaProductIds.isEmpty()
            ? Map.of()
            : catalogApi.findProductsByIds(positiveDeltaProductIds);

        List<Order.OrderLineSpec> finalLines = new ArrayList<>(desiredQtyByProductId.size());
        for (Long productId : allProductIds) {
            Integer desiredQty = desiredQtyByProductId.get(productId);
            if (desiredQty == null) {
                continue;
            }
            OrderItem existing = currentItemsByProductId.get(productId);
            int oldQty = (existing != null) ? existing.getQuantity() : 0;
            int delta = desiredQty - oldQty;
            if (delta > 0) {
                ProductSummary product = liveProductsById.get(productId);
                if (product == null) {
                    throw new ResourceNotFoundException("Product not found: " + productId);
                }
                if (!product.active()) {
                    throw new ConflictException("Product is inactive and cannot be ordered: " + productId);
                }
                finalLines.add(new Order.OrderLineSpec(productId, desiredQty, product.unitPrice()));
            } else {
                finalLines.add(new Order.OrderLineSpec(productId, desiredQty, existing.getUnitPrice()));
            }
        }

        // Validate MAX_TOTAL_AMOUNT before acquiring stock locks.
        Order.previewValidatedTotal(finalLines);

        inventoryApi.adjustReservationsForOrder(order.getId(), deltas, "ORDER_MOD:" + order.getId());

        order.applyItemModifications(finalLines, request.reason(), OrderActor.of(currentUser));
        Order saved = orderRepository.saveAndFlush(order);
        List<OrderStatusHistory> history = historyRepository.findByOrderIdOrderByOccurredAtAscIdAsc(saved.getId());
        return OrderResponse.from(saved, history);
    }

    @Transactional
    OrderResponse transitionOrder(UUID orderId, TransitionOrderRequest request, AuthenticatedUser currentUser) {
        if (!currentUser.isAdmin()) {
            throw new ForbiddenException("Only admins can transition order status");
        }
        Order order = orderRepository.findByIdForUpdate(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));

        order.transitionTo(request.targetStatus(), request.reason(), OrderActor.of(currentUser));

        Order saved = orderRepository.saveAndFlush(order);
        List<OrderStatusHistory> history = historyRepository.findByOrderIdOrderByOccurredAtAscIdAsc(saved.getId());
        return OrderResponse.from(saved, history);
    }

    OrderResponse getOrder(UUID orderId, AuthenticatedUser currentUser) {
        Order order = orderRepository.findByIdWithItems(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));
        assertOrderAccess(order, currentUser);
        List<OrderStatusHistory> history = historyRepository.findByOrderIdOrderByOccurredAtAscIdAsc(orderId);
        return OrderResponse.from(order, history);
    }

    List<OrderStatusHistoryResponse> getOrderHistory(UUID orderId, AuthenticatedUser currentUser) {
        Order order = orderRepository.findById(orderId)
            .orElseThrow(() -> new ResourceNotFoundException("Order not found: " + orderId));
        assertOrderAccess(order, currentUser);
        return historyRepository.findByOrderIdOrderByOccurredAtAscIdAsc(orderId).stream()
            .map(OrderStatusHistoryResponse::from)
            .toList();
    }

    List<OrderResponse> listOrders(OrderStatus status, Long requestedCustomerId, AuthenticatedUser currentUser) {
        Long effectiveCustomerId;
        if (currentUser.isAdmin()) {
            effectiveCustomerId = requestedCustomerId;
        } else {
            if (requestedCustomerId != null && !requestedCustomerId.equals(currentUser.id())) {
                throw new ForbiddenException("Customers can only view their own orders");
            }
            effectiveCustomerId = currentUser.id();
        }

        List<Order> orders;
        if (status != null && effectiveCustomerId != null) {
            orders = orderRepository.findAllByStatusAndCustomerIdWithItems(status, effectiveCustomerId);
        } else if (status != null) {
            orders = orderRepository.findAllByStatusWithItems(status);
        } else if (effectiveCustomerId != null) {
            orders = orderRepository.findAllByCustomerIdWithItems(effectiveCustomerId);
        } else {
            orders = orderRepository.findAllWithItems();
        }

        if (orders.isEmpty()) {
            return List.of();
        }

        List<UUID> orderIds = orders.stream().map(Order::getId).toList();
        Map<UUID, List<OrderStatusHistory>> historyByOrderId = historyRepository
            .findByOrderIdInOrderByOccurredAtAscIdAsc(orderIds)
            .stream()
            .collect(Collectors.groupingBy(h -> h.getOrder().getId()));

        return orders.stream()
            .map(order -> OrderResponse.from(order, historyByOrderId.getOrDefault(order.getId(), List.of())))
            .toList();
    }

    private void assertOrderAccess(Order order, AuthenticatedUser currentUser) {
        if (!currentUser.isAdmin() && !Objects.equals(order.getCustomerId(), currentUser.id())) {
            throw new ForbiddenException("You do not have access to this order");
        }
    }
}
