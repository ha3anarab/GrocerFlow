package com.hassan.GrocerFlow.ordering.internal;

import com.hassan.GrocerFlow.identity.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/orders")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    public ResponseEntity<OrderResponse> placeOrder(
        @Valid @RequestBody PlaceOrderRequest request,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        PlaceOrderResult result = orderService.placeOrder(request, currentUser);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        return ResponseEntity.status(status).body(result.order());
    }

    @GetMapping
    public List<OrderResponse> listOrders(
        @RequestParam(required = false) OrderStatus status,
        @RequestParam(required = false) @Positive Long customerId,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return orderService.listOrders(status, customerId, currentUser);
    }

    @GetMapping("/{orderId}")
    public OrderResponse getOrder(
        @PathVariable UUID orderId,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return orderService.getOrder(orderId, currentUser);
    }

    @GetMapping("/{orderId}/history")
    public List<OrderStatusHistoryResponse> getOrderHistory(
        @PathVariable UUID orderId,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return orderService.getOrderHistory(orderId, currentUser);
    }

    @PostMapping("/{orderId}/cancel")
    public OrderResponse cancelOrder(
        @PathVariable UUID orderId,
        @Valid @RequestBody(required = false) CancelOrderRequest request,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        String reason = (request != null) ? request.reason() : null;
        return orderService.cancelOrder(orderId, reason, currentUser);
    }

    @PostMapping("/{orderId}/transition")
    public OrderResponse transitionOrder(
        @PathVariable UUID orderId,
        @Valid @RequestBody TransitionOrderRequest request,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return orderService.transitionOrder(orderId, request, currentUser);
    }
}
