package com.hassan.GrocerFlow.ordering.internal;

import com.hassan.GrocerFlow.catalog.CatalogApi;
import com.hassan.GrocerFlow.catalog.ProductSummary;
import com.hassan.GrocerFlow.shared.ConflictException;
import com.hassan.GrocerFlow.shared.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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
    public CartResponse createCart(CreateCartRequest request) {
        Long customerId = (request != null) ? request.customerId() : null;
        Cart saved = cartRepository.saveAndFlush(Cart.builder().customerId(customerId).build());
        return CartResponse.from(saved);
    }

    public CartResponse getCart(UUID cartId) {
        return CartResponse.from(getRequiredCart(cartId));
    }

    @Transactional
    public CartResponse addItem(UUID cartId, AddCartItemRequest request) {
        Cart cart = getRequiredCart(cartId);
        ProductSummary product = getRequiredActiveProduct(request.productId());
        cart.addOrIncrementItem(product.id(), request.quantity(), product.unitPrice());
        Cart saved = cartRepository.saveAndFlush(cart);
        return CartResponse.from(saved);
    }

    @Transactional
    public CartResponse updateItem(UUID cartId, Long productId, UpdateCartItemRequest request) {
        Cart cart = getRequiredCart(cartId);
        ProductSummary product = getRequiredActiveProduct(productId);
        cart.updateItemQuantity(product.id(), request.quantity(), product.unitPrice());
        Cart saved = cartRepository.saveAndFlush(cart);
        return CartResponse.from(saved);
    }

    @Transactional
    public CartResponse removeItem(UUID cartId, Long productId) {
        Cart cart = getRequiredCart(cartId);
        cart.removeItem(productId);
        Cart saved = cartRepository.saveAndFlush(cart);
        return CartResponse.from(saved);
    }

    private Cart getRequiredCart(UUID cartId) {
        return cartRepository.findByIdWithItems(cartId)
            .orElseThrow(() -> new ResourceNotFoundException("Cart not found: " + cartId));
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
