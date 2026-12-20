package com.hassan.GrocerFlow.ordering.internal;

import com.hassan.GrocerFlow.catalog.CatalogApi;
import com.hassan.GrocerFlow.catalog.ProductSummary;
import com.hassan.GrocerFlow.identity.AuthenticatedUser;
import com.hassan.GrocerFlow.shared.ConflictException;
import com.hassan.GrocerFlow.shared.ForbiddenException;
import com.hassan.GrocerFlow.shared.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.UUID;

@Service
@Transactional(readOnly = true)
public class CartService {

    private final CartRepository cartRepository;
    private final CatalogApi catalogApi;

    public CartService(CartRepository cartRepository, CatalogApi catalogApi) {
        this.cartRepository = cartRepository;
        this.catalogApi = catalogApi;
    }

    @Transactional
    public CartResponse createCart(AuthenticatedUser currentUser) {
        Cart saved = cartRepository.saveAndFlush(Cart.builder().customerId(currentUser.id()).build());
        return CartResponse.from(saved);
    }

    public CartResponse getCart(UUID cartId, AuthenticatedUser currentUser) {
        return CartResponse.from(getRequiredOwnedCart(cartId, currentUser));
    }

    @Transactional
    public CartResponse addItem(UUID cartId, AddCartItemRequest request, AuthenticatedUser currentUser) {
        Cart cart = getRequiredOwnedCartForUpdate(cartId, currentUser);
        ProductSummary product = getRequiredActiveProduct(request.productId());
        cart.addOrIncrementItem(product.id(), request.quantity(), product.unitPrice());
        Cart saved = cartRepository.saveAndFlush(cart);
        return CartResponse.from(saved);
    }

    @Transactional
    public CartResponse updateItem(
        UUID cartId,
        Long productId,
        UpdateCartItemRequest request,
        AuthenticatedUser currentUser
    ) {
        Cart cart = getRequiredOwnedCartForUpdate(cartId, currentUser);
        ProductSummary product = getRequiredActiveProduct(productId);
        cart.updateItemQuantity(product.id(), request.quantity(), product.unitPrice());
        Cart saved = cartRepository.saveAndFlush(cart);
        return CartResponse.from(saved);
    }

    @Transactional
    public CartResponse removeItem(UUID cartId, Long productId, AuthenticatedUser currentUser) {
        Cart cart = getRequiredOwnedCartForUpdate(cartId, currentUser);
        cart.removeItem(productId);
        Cart saved = cartRepository.saveAndFlush(cart);
        return CartResponse.from(saved);
    }

    private Cart getRequiredOwnedCart(UUID cartId, AuthenticatedUser currentUser) {
        Cart cart = cartRepository.findByIdWithItems(cartId)
            .orElseThrow(() -> new ResourceNotFoundException("Cart not found: " + cartId));
        if (!Objects.equals(cart.getCustomerId(), currentUser.id())) {
            throw new ForbiddenException("You do not have access to this cart");
        }
        return cart;
    }

    private Cart getRequiredOwnedCartForUpdate(UUID cartId, AuthenticatedUser currentUser) {
        Cart cart = cartRepository.findByIdForUpdate(cartId)
            .orElseThrow(() -> new ResourceNotFoundException("Cart not found: " + cartId));
        if (!Objects.equals(cart.getCustomerId(), currentUser.id())) {
            throw new ForbiddenException("You do not have access to this cart");
        }
        return cart;
    }

    private ProductSummary getRequiredActiveProduct(Long productId) {
        ProductSummary product = catalogApi.findProductById(productId)
            .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + productId));
        if (!product.active()) {
            throw new ConflictException("Product is inactive and cannot be added to cart: " + productId);
        }
        return product;
    }
}
