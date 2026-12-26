package com.hassan.GrocerFlow.ordering.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "order_status_history")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrderStatusHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, updatable = false)
    private Order order;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private OrderStatus status;

    @Column(updatable = false, length = 255)
    private String reason;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "actor_id", updatable = false)
    private Long actorId;

    @Enumerated(EnumType.STRING)
    @Column(name = "actor_role", updatable = false, length = 20)
    private OrderActorRole actorRole;

    OrderStatusHistory(Order order, OrderStatus status, String reason, Instant occurredAt, OrderActor actor) {
        this.order = Objects.requireNonNull(order, "Order must not be null");
        this.status = Objects.requireNonNull(status, "Order status must not be null");
        this.reason = reason;
        this.occurredAt = (occurredAt != null) ? occurredAt : Instant.now();
        OrderActor nonNullActor = Objects.requireNonNull(actor, "Order actor must not be null");
        this.actorId = nonNullActor.id();
        this.actorRole = nonNullActor.role();
    }
}
