package com.hassan.GrocerFlow.ordering.internal;

import com.hassan.GrocerFlow.identity.AuthenticatedUser;
import com.hassan.GrocerFlow.shared.BadRequestException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpHeaders;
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
        return responseWithEtag(status, result.order());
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
    public ResponseEntity<OrderResponse> getOrder(
        @PathVariable UUID orderId,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return responseWithEtag(HttpStatus.OK, orderService.getOrder(orderId, currentUser));
    }

    @GetMapping("/{orderId}/history")
    public List<OrderStatusHistoryResponse> getOrderHistory(
        @PathVariable UUID orderId,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return orderService.getOrderHistory(orderId, currentUser);
    }

    @PostMapping("/{orderId}/cancel")
    public ResponseEntity<OrderResponse> cancelOrder(
        @PathVariable UUID orderId,
        @Valid @RequestBody(required = false) CancelOrderRequest request,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        String reason = (request != null) ? request.reason() : null;
        return responseWithEtag(HttpStatus.OK, orderService.cancelOrder(orderId, reason, currentUser));
    }

    @PatchMapping("/{orderId}/items")
    public ResponseEntity<OrderResponse> modifyOrderItems(
        @PathVariable UUID orderId,
        @RequestHeader(value = HttpHeaders.IF_MATCH, required = false) String ifMatch,
        @Valid @RequestBody ModifyOrderItemsRequest request,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        Long expectedVersion = resolveExpectedVersion(ifMatch, request.expectedVersion());
        OrderResponse updated = orderService.modifyOrderItems(orderId, expectedVersion, request, currentUser);
        return responseWithEtag(HttpStatus.OK, updated);
    }

    @PostMapping("/{orderId}/transition")
    public ResponseEntity<OrderResponse> transitionOrder(
        @PathVariable UUID orderId,
        @Valid @RequestBody TransitionOrderRequest request,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return responseWithEtag(HttpStatus.OK, orderService.transitionOrder(orderId, request, currentUser));
    }

    private static ResponseEntity<OrderResponse> responseWithEtag(HttpStatus status, OrderResponse order) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status);
        if (order.version() != null) {
            builder.eTag(String.valueOf(order.version()));
        }
        return builder.body(order);
    }

    private static Long resolveExpectedVersion(String ifMatch, Long bodyExpectedVersion) {
        Long headerVersion = (ifMatch != null) ? parseIfMatchVersion(ifMatch) : null;
        if (headerVersion == null && bodyExpectedVersion == null) {
            throw new BadRequestException("Either expectedVersion or If-Match header is required");
        }
        if (headerVersion != null && bodyExpectedVersion != null && !headerVersion.equals(bodyExpectedVersion)) {
            throw new BadRequestException("Conflicting expectedVersion and If-Match header values");
        }
        return (headerVersion != null) ? headerVersion : bodyExpectedVersion;
    }

    private static Long parseIfMatchVersion(String ifMatch) {
        String trimmed = ifMatch.trim();
        if (trimmed.isEmpty()) {
            throw new BadRequestException("Invalid If-Match header value");
        }
        String candidate = trimmed;
        if (candidate.length() >= 2 && candidate.startsWith("\"") && candidate.endsWith("\"")) {
            candidate = candidate.substring(1, candidate.length() - 1);
        }
        if (candidate.isEmpty()) {
            throw new BadRequestException("Invalid If-Match header value");
        }
        for (int i = 0; i < candidate.length(); i++) {
            char c = candidate.charAt(i);
            if (c < '0' || c > '9') {
                throw new BadRequestException("Invalid If-Match header value: expected quoted numeric order version");
            }
        }
        try {
            return Long.parseLong(candidate);
        } catch (NumberFormatException ex) {
            throw new BadRequestException("Invalid If-Match header value: version out of range");
        }
    }
}
