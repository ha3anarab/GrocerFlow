package com.hassan.GrocerFlow.ordering.internal;

import com.hassan.GrocerFlow.shared.AuditableEntity;
import com.hassan.GrocerFlow.shared.BadRequestException;
import com.hassan.GrocerFlow.shared.ConflictException;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "orders")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Order extends AuditableEntity {

    static final int MAX_ITEM_QUANTITY = 99;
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

    @Version
    @Column(nullable = false)
    private Long version;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("id ASC")
    private List<OrderItem> items = new ArrayList<>();

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("occurredAt ASC, id ASC")
    private List<OrderStatusHistory> statusHistory = new ArrayList<>();

    record OrderLineSpec(Long productId, int quantity, BigDecimal unitPrice) {
    }

    private Order(String idempotencyKey, Long customerId, List<OrderLineSpec> lines, OrderActor actor) {
        Objects.requireNonNull(actor, "Order actor must not be null");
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
        this.statusHistory.add(new OrderStatusHistory(this, OrderStatus.PENDING, "ORDER_CREATED", Instant.now(), actor));
    }

    static Order createPending(String idempotencyKey, Long customerId, List<OrderLineSpec> lines, OrderActor actor) {
        return new Order(idempotencyKey, customerId, lines, actor);
    }

    void confirm(Instant confirmedAt, OrderActor actor) {
        Objects.requireNonNull(actor, "Order actor must not be null");
        if (!this.status.canTransitionTo(OrderStatus.CONFIRMED)) {
            throw new ConflictException("Cannot transition order from " + this.status + " to CONFIRMED");
        }
        Instant timestamp = (confirmedAt != null) ? confirmedAt : Instant.now();
        this.status = OrderStatus.CONFIRMED;
        this.placedAt = timestamp;
        touchUpdatedAt();
        this.statusHistory.add(new OrderStatusHistory(this, OrderStatus.CONFIRMED, "STOCK_RESERVED", timestamp, actor));
    }

    void cancel(String reason, OrderActor actor) {
        Objects.requireNonNull(actor, "Order actor must not be null");
        if (!this.status.canTransitionTo(OrderStatus.CANCELLED)) {
            if (this.status.isPastCutoff()) {
                throw new ConflictException("Order cannot be cancelled after picking has started (current status: " + this.status + ")");
            }
            throw new ConflictException("Cannot transition order from " + this.status + " to CANCELLED");
        }
        if (this.status == OrderStatus.PENDING && actor.role() == OrderActorRole.CUSTOMER) {
            throw new ConflictException("Customers can only cancel CONFIRMED orders (current status: PENDING)");
        }
        String normalizedReason = normalizeReason(reason, "CANCELLED");
        this.status = OrderStatus.CANCELLED;
        touchUpdatedAt();
        this.statusHistory.add(new OrderStatusHistory(this, OrderStatus.CANCELLED, normalizedReason, Instant.now(), actor));
    }

    void transitionTo(OrderStatus targetStatus, String reason, OrderActor actor) {
        Objects.requireNonNull(targetStatus, "Target order status must not be null");
        Objects.requireNonNull(actor, "Order actor must not be null");
        if (targetStatus == OrderStatus.CONFIRMED) {
            throw new ConflictException("Use confirm() to transition order to CONFIRMED");
        }
        if (targetStatus == OrderStatus.CANCELLED) {
            throw new ConflictException("Use cancel() to cancel an order");
        }
        if (!this.status.canTransitionTo(targetStatus)) {
            throw new ConflictException("Cannot transition order from " + this.status + " to " + targetStatus);
        }
        String normalizedReason = normalizeReason(reason, "STATUS_TRANSITION:" + targetStatus.name());
        this.status = targetStatus;
        touchUpdatedAt();
        this.statusHistory.add(new OrderStatusHistory(this, targetStatus, normalizedReason, Instant.now(), actor));
    }

    void assertModifiable() {
        if (!this.status.isModifiable()) {
            if (this.status.isPastCutoff()) {
                throw new ConflictException("Order cannot be modified after picking has started (current status: " + this.status + ")");
            }
            throw new ConflictException("Order can only be modified in CONFIRMED status (current status: " + this.status + ")");
        }
    }

    static BigDecimal previewValidatedTotal(List<OrderLineSpec> lines) {
        if (lines == null || lines.isEmpty()) {
            throw new BadRequestException("Order must contain at least one item");
        }
        Set<Long> seenProducts = new HashSet<>();
        BigDecimal total = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        for (OrderLineSpec line : lines) {
            Objects.requireNonNull(line, "Order line must not be null");
            Objects.requireNonNull(line.productId(), "Product id must not be null");
            if (!seenProducts.add(line.productId())) {
                throw new IllegalArgumentException("Duplicate product in order lines: " + line.productId());
            }
            if (line.quantity() <= 0 || line.quantity() > MAX_ITEM_QUANTITY) {
                throw new BadRequestException("Quantity per item must be between 1 and " + MAX_ITEM_QUANTITY);
            }
            if (line.unitPrice() == null || line.unitPrice().signum() < 0) {
                throw new IllegalArgumentException("Unit price must be non-null and >= 0");
            }
            BigDecimal unitPrice = line.unitPrice().setScale(2, RoundingMode.HALF_UP);
            BigDecimal lineTotal = unitPrice.multiply(BigDecimal.valueOf(line.quantity()))
                .setScale(2, RoundingMode.HALF_UP);
            total = total.add(lineTotal);
        }
        BigDecimal scaledTotal = total.setScale(2, RoundingMode.HALF_UP);
        if (scaledTotal.compareTo(MAX_TOTAL_AMOUNT) > 0) {
            throw new BadRequestException("Order total exceeds maximum supported amount of " + MAX_TOTAL_AMOUNT);
        }
        return scaledTotal;
    }

    void applyItemModifications(List<OrderLineSpec> finalLines, String reason, OrderActor actor) {
        Objects.requireNonNull(actor, "Order actor must not be null");
        assertModifiable();
        BigDecimal newTotal = previewValidatedTotal(finalLines);

        Map<Long, OrderLineSpec> desiredByProductId = new LinkedHashMap<>();
        for (OrderLineSpec spec : finalLines) {
            desiredByProductId.put(spec.productId(), spec);
        }

        this.items.removeIf(item -> !desiredByProductId.containsKey(item.getProductId()));

        Set<Long> existingProductIds = new HashSet<>();
        for (OrderItem existing : this.items) {
            existingProductIds.add(existing.getProductId());
            OrderLineSpec spec = desiredByProductId.get(existing.getProductId());
            if (existing.getQuantity() != spec.quantity()
                || existing.getUnitPrice().compareTo(spec.unitPrice()) != 0) {
                existing.updateQuantityAndPrice(spec.quantity(), spec.unitPrice());
            }
        }
        for (OrderLineSpec spec : finalLines) {
            if (!existingProductIds.contains(spec.productId())) {
                this.items.add(new OrderItem(this, spec.productId(), spec.quantity(), spec.unitPrice()));
            }
        }

        this.totalAmount = newTotal;
        touchUpdatedAt();
        this.statusHistory.add(
            new OrderStatusHistory(
                this,
                OrderStatus.CONFIRMED,
                normalizeReason(reason, "ORDER_ITEMS_MODIFIED"),
                Instant.now(),
                actor
            )
        );
    }

    private static String normalizeReason(String reason, String defaultReason) {
        String normalized = (reason == null || reason.isBlank()) ? defaultReason : reason.trim();
        return (normalized.length() > 255) ? normalized.substring(0, 255) : normalized;
    }
}
