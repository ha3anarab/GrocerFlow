package com.hassan.GrocerFlow.inventory.internal;

import com.hassan.GrocerFlow.shared.BadRequestException;
import com.hassan.GrocerFlow.shared.ConflictException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Entity
@Table(name = "stock")
@EntityListeners(AuditingEntityListener.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Stock {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "product_id", nullable = false, unique = true)
    private Long productId;

    @Column(name = "quantity_on_hand", nullable = false)
    private int quantityOnHand;

    @Version
    @Column(nullable = false)
    private Long version;

    @LastModifiedDate
    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Builder
    private Stock(Long productId, int quantityOnHand) {
        this.productId = Objects.requireNonNull(productId, "Product id must not be null");
        if (quantityOnHand < 0) {
            throw new IllegalArgumentException("Initial quantityOnHand must be >= 0");
        }
        this.quantityOnHand = quantityOnHand;
    }

    void applyDelta(int delta) {
        long updated = (long) this.quantityOnHand + delta;
        if (updated < 0) {
            throw new ConflictException(
                "Insufficient stock for product " + productId + ": current=" + quantityOnHand + ", delta=" + delta
            );
        }
        if (updated > Integer.MAX_VALUE) {
            throw new BadRequestException("Stock quantity overflow for product " + productId);
        }
        this.quantityOnHand = (int) updated;
    }
}
