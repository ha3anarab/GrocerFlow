package com.hassan.GrocerFlow.ordering.internal;

import com.hassan.GrocerFlow.identity.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/carts")
public class CartController {

    private final CartService cartService;

    public CartController(CartService cartService) {
        this.cartService = cartService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public CartResponse createCart(@AuthenticationPrincipal AuthenticatedUser currentUser) {
        return cartService.createCart(currentUser);
    }

    @GetMapping("/{cartId}")
    public CartResponse getCart(
        @PathVariable UUID cartId,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return cartService.getCart(cartId, currentUser);
    }

    @PostMapping("/{cartId}/items")
    public CartResponse addItem(
        @PathVariable UUID cartId,
        @Valid @RequestBody AddCartItemRequest request,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return cartService.addItem(cartId, request, currentUser);
    }

    @PutMapping("/{cartId}/items/{productId}")
    public CartResponse updateItem(
        @PathVariable UUID cartId,
        @PathVariable @Positive Long productId,
        @Valid @RequestBody UpdateCartItemRequest request,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return cartService.updateItem(cartId, productId, request, currentUser);
    }

    @DeleteMapping("/{cartId}/items/{productId}")
    public CartResponse removeItem(
        @PathVariable UUID cartId,
        @PathVariable @Positive Long productId,
        @AuthenticationPrincipal AuthenticatedUser currentUser
    ) {
        return cartService.removeItem(cartId, productId, currentUser);
    }
}
