package com.hassan.GrocerFlow.ordering.internal;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
class OrderService {

    private final OrderPersistenceService orderPersistenceService;

    OrderService(OrderPersistenceService orderPersistenceService) {
        this.orderPersistenceService = orderPersistenceService;
    }

    PlaceOrderResult placeOrder(PlaceOrderRequest request) {
        String idempotencyKey = request.idempotencyKey().toString();

        Optional<OrderResponse> existing = orderPersistenceService.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return new PlaceOrderResult(existing.get(), false);
        }

        try {
            return orderPersistenceService.createOrderFromCart(
                request.cartId(),
                idempotencyKey,
                request.customerId()
            );
        } catch (DataIntegrityViolationException ex) {
            Optional<OrderResponse> concurrentExisting = orderPersistenceService.findByIdempotencyKey(idempotencyKey);
            if (concurrentExisting.isPresent()) {
                return new PlaceOrderResult(concurrentExisting.get(), false);
            }
            throw ex;
        }
    }

    OrderResponse getOrder(UUID orderId) {
        return orderPersistenceService.getOrder(orderId);
    }

    List<OrderResponse> listOrders(OrderStatus status, Long customerId) {
        return orderPersistenceService.listOrders(status, customerId);
    }

    List<OrderStatusHistoryResponse> getOrderHistory(UUID orderId) {
        return orderPersistenceService.getOrderHistory(orderId);
    }
}
