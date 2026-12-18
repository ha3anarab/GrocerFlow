package com.hassan.GrocerFlow.ordering.internal;

import com.hassan.GrocerFlow.shared.BadRequestException;
import com.hassan.GrocerFlow.shared.ResourceNotFoundException;
import com.hassan.GrocerFlow.shared.AuditableEntity;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "carts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Cart extends AuditableEntity {

    static final int MAX_ITEM_QUANTITY = 99;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "customer_id")
    private Long customerId;

    @OneToMany(mappedBy = "cart", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("id ASC")
    private List<CartItem> items = new ArrayList<>();

    @Builder
    private Cart(Long customerId) {
        this.customerId = customerId;
    }

    void addOrIncrementItem(Long productId, int quantity, BigDecimal unitPrice) {
        Objects.requireNonNull(productId, "Product id must not be null");
        validateQuantityAndPrice(quantity, unitPrice);

        CartItem existing = findItem(productId);
        if (existing != null) {
            int newQuantity;
            try {
                newQuantity = Math.addExact(existing.getQuantity(), quantity);
            } catch (ArithmeticException ex) {
                throw new BadRequestException("Cart item quantity overflow for product " + productId);
            }
            if (newQuantity > MAX_ITEM_QUANTITY) {
                throw new BadRequestException("Quantity per item cannot exceed " + MAX_ITEM_QUANTITY);
            }
            existing.updateQuantityAndPrice(newQuantity, unitPrice);
            touchUpdatedAt();
            return;
        }
        items.add(new CartItem(this, productId, quantity, unitPrice));
        touchUpdatedAt();
    }

    void updateItemQuantity(Long productId, int quantity, BigDecimal unitPrice) {
        Objects.requireNonNull(productId, "Product id must not be null");
        validateQuantityAndPrice(quantity, unitPrice);

        CartItem existing = findItem(productId);
        if (existing == null) {
            throw new ResourceNotFoundException("Product " + productId + " not found in cart " + id);
        }
        existing.updateQuantityAndPrice(quantity, unitPrice);
        touchUpdatedAt();
    }

    void removeItem(Long productId) {
        Objects.requireNonNull(productId, "Product id must not be null");
        boolean removed = items.removeIf(item -> item.getProductId().equals(productId));
        if (!removed) {
            throw new ResourceNotFoundException("Product " + productId + " not found in cart " + id);
        }
        touchUpdatedAt();
    }

    void clearItems() {
        items.clear();
        touchUpdatedAt();
    }

    BigDecimal calculateSubtotal() {
        return items.stream()
            .map(CartItem::lineTotal)
            .reduce(BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP), BigDecimal::add);
    }

    private CartItem findItem(Long productId) {
        for (CartItem item : items) {
            if (item.getProductId().equals(productId)) {
                return item;
            }
        }
        return null;
    }

    private void validateQuantityAndPrice(int quantity, BigDecimal unitPrice) {
        if (quantity <= 0) {
            throw new BadRequestException("Quantity must be greater than 0");
        }
        if (quantity > MAX_ITEM_QUANTITY) {
            throw new BadRequestException("Quantity per item cannot exceed " + MAX_ITEM_QUANTITY);
        }
        if (unitPrice == null || unitPrice.signum() < 0) {
            throw new BadRequestException("Unit price must be non-null and >= 0");
        }
    }
}
