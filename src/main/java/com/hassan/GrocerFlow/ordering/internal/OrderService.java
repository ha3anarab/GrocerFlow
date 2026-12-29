package com.hassan.GrocerFlow.ordering.internal;

import com.hassan.GrocerFlow.identity.AuthenticatedUser;
import com.hassan.GrocerFlow.shared.ConflictException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Service
class OrderService {

    private final OrderPersistenceService orderPersistenceService;

    OrderService(OrderPersistenceService orderPersistenceService) {
        this.orderPersistenceService = orderPersistenceService;
    }

    PlaceOrderResult placeOrder(PlaceOrderRequest request, AuthenticatedUser currentUser) {
        String idempotencyKey = request.idempotencyKey().toString();

        Optional<OrderResponse> existing = orderPersistenceService.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return resolveExistingIdempotentOrder(existing.get(), currentUser);
        }

        try {
            return orderPersistenceService.createOrderFromCart(
                request.cartId(),
                idempotencyKey,
                currentUser
            );
        } catch (DataIntegrityViolationException ex) {
            Optional<OrderResponse> concurrentExisting = orderPersistenceService.findByIdempotencyKey(idempotencyKey);
            if (concurrentExisting.isPresent()) {
                return resolveExistingIdempotentOrder(concurrentExisting.get(), currentUser);
            }
            throw ex;
        }
    }

    OrderResponse getOrder(UUID orderId, AuthenticatedUser currentUser) {
        return orderPersistenceService.getOrder(orderId, currentUser);
    }

    List<OrderResponse> listOrders(OrderStatus status, Long requestedCustomerId, AuthenticatedUser currentUser) {
        return orderPersistenceService.listOrders(status, requestedCustomerId, currentUser);
    }

    List<OrderStatusHistoryResponse> getOrderHistory(UUID orderId, AuthenticatedUser currentUser) {
        return orderPersistenceService.getOrderHistory(orderId, currentUser);
    }

    OrderResponse cancelOrder(UUID orderId, String reason, AuthenticatedUser currentUser) {
        return orderPersistenceService.cancelOrder(orderId, reason, currentUser);
    }

    OrderResponse modifyOrderItems(
        UUID orderId,
        Long expectedVersion,
        ModifyOrderItemsRequest request,
        AuthenticatedUser currentUser
    ) {
        return orderPersistenceService.modifyOrderItems(orderId, expectedVersion, request, currentUser);
    }

    OrderResponse transitionOrder(UUID orderId, TransitionOrderRequest request, AuthenticatedUser currentUser) {
        return orderPersistenceService.transitionOrder(orderId, request, currentUser);
    }

    private PlaceOrderResult resolveExistingIdempotentOrder(OrderResponse existing, AuthenticatedUser currentUser) {
        if (!Objects.equals(existing.customerId(), currentUser.id())) {
            throw new ConflictException("Idempotency key conflicts with an existing order");
        }
        return new PlaceOrderResult(existing, false);
    }
}
