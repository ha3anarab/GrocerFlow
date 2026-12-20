package com.hassan.GrocerFlow.inventory.internal;

import com.hassan.GrocerFlow.shared.ConflictException;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "reservations")
@EntityListeners(AuditingEntityListener.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Reservation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_id", nullable = false, updatable = false)
    private UUID orderId;

    @Column(name = "product_id", nullable = false, updatable = false)
    private Long productId;

    @Column(nullable = false, updatable = false)
    private int quantity;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ReservationStatus status;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "released_at")
    private Instant releasedAt;

    private Reservation(UUID orderId, Long productId, int quantity) {
        this.orderId = Objects.requireNonNull(orderId, "Order id must not be null");
        this.productId = Objects.requireNonNull(productId, "Product id must not be null");
        if (quantity <= 0) {
            throw new IllegalArgumentException("Reservation quantity must be > 0");
        }
        this.quantity = quantity;
        this.status = ReservationStatus.ACTIVE;
        this.releasedAt = null;
    }

    static Reservation createActive(UUID orderId, Long productId, int quantity) {
        return new Reservation(orderId, productId, quantity);
    }

    void release(Instant releasedAt) {
        if (this.status != ReservationStatus.ACTIVE) {
            throw new ConflictException("Cannot release reservation in status " + this.status);
        }
        this.status = ReservationStatus.RELEASED;
        this.releasedAt = (releasedAt != null) ? releasedAt : Instant.now();
    }
}
