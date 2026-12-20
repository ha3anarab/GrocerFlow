package com.hassan.GrocerFlow.ordering.internal;

import com.hassan.GrocerFlow.shared.BadRequestException;
import com.hassan.GrocerFlow.shared.ConflictException;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityListeners;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

@Entity
@Table(name = "orders")
@EntityListeners(AuditingEntityListener.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Order {

    static final BigDecimal MAX_TOTAL_AMOUNT = new BigDecimal("9999999999.99");

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "idempotency_key", nullable = false, unique = true, updatable = false, length = 36)
    private String idempotencyKey;

    @Column(name = "customer_id", updatable = false)
    private Long customerId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OrderStatus status;

    @Column(name = "total_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalAmount;

    @Column(name = "placed_at")
    private Instant placedAt;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("id ASC")
    private List<OrderItem> items = new ArrayList<>();

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("occurredAt ASC, id ASC")
    private List<OrderStatusHistory> statusHistory = new ArrayList<>();

    record OrderLineSpec(Long productId, int quantity, BigDecimal unitPrice) {
    }

    private Order(String idempotencyKey, Long customerId, List<OrderLineSpec> lines) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 36) {
            throw new IllegalArgumentException("Idempotency key must be non-blank and <= 36 characters");
        }
        if (lines == null || lines.isEmpty()) {
            throw new IllegalArgumentException("Order must contain at least one item");
        }

        this.idempotencyKey = idempotencyKey;
        this.customerId = customerId;
        this.status = OrderStatus.PENDING;
        this.placedAt = null;

        Set<Long> seenProducts = new HashSet<>();
        BigDecimal total = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        for (OrderLineSpec line : lines) {
            Objects.requireNonNull(line, "Order line must not be null");
            if (!seenProducts.add(line.productId())) {
                throw new IllegalArgumentException("Duplicate product in order lines: " + line.productId());
            }
            OrderItem item = new OrderItem(this, line.productId(), line.quantity(), line.unitPrice());
            this.items.add(item);
            total = total.add(item.lineTotal());
        }
        BigDecimal scaledTotal = total.setScale(2, RoundingMode.HALF_UP);
        if (scaledTotal.compareTo(MAX_TOTAL_AMOUNT) > 0) {
            throw new BadRequestException("Order total exceeds maximum supported amount of " + MAX_TOTAL_AMOUNT);
        }
        this.totalAmount = scaledTotal;
        this.statusHistory.add(new OrderStatusHistory(this, OrderStatus.PENDING, "ORDER_CREATED", Instant.now()));
    }

    static Order createPending(String idempotencyKey, Long customerId, List<OrderLineSpec> lines) {
        return new Order(idempotencyKey, customerId, lines);
    }

    void confirm(Instant confirmedAt) {
        if (this.status != OrderStatus.PENDING) {
            throw new ConflictException("Cannot transition order from " + this.status + " to CONFIRMED");
        }
        Instant timestamp = (confirmedAt != null) ? confirmedAt : Instant.now();
        this.status = OrderStatus.CONFIRMED;
        this.placedAt = timestamp;
        this.statusHistory.add(new OrderStatusHistory(this, OrderStatus.CONFIRMED, "STOCK_RESERVED", timestamp));
    }

    void cancel(String reason) {
        if (this.status != OrderStatus.PENDING) {
            throw new ConflictException("Cannot transition order from " + this.status + " to CANCELLED");
        }
        String normalizedReason = (reason == null || reason.isBlank()) ? "CANCELLED" : reason.trim();
        if (normalizedReason.length() > 255) {
            normalizedReason = normalizedReason.substring(0, 255);
        }
        this.status = OrderStatus.CANCELLED;
        this.statusHistory.add(new OrderStatusHistory(this, OrderStatus.CANCELLED, normalizedReason, Instant.now()));
    }
}
