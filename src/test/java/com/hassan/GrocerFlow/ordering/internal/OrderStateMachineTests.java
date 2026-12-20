package com.hassan.GrocerFlow.ordering.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hassan.GrocerFlow.shared.BadRequestException;
import com.hassan.GrocerFlow.shared.ConflictException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class OrderStateMachineTests {

    @Test
    void createPending_computesTotalAndRecordsInitialHistory() {
        Order order = Order.createPending(
            "idem-key-1",
            42L,
            List.of(
                new Order.OrderLineSpec(1L, 2, new BigDecimal("3.50")),
                new Order.OrderLineSpec(2L, 3, new BigDecimal("1.25"))
            )
        );

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(order.getPlacedAt()).isNull();
        assertThat(order.getTotalAmount()).isEqualByComparingTo("10.75");
        assertThat(order.getItems()).hasSize(2);
        assertThat(order.getStatusHistory()).hasSize(1);
        assertThat(order.getStatusHistory().get(0).getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(order.getStatusHistory().get(0).getReason()).isEqualTo("ORDER_CREATED");
    }

    @Test
    void confirm_fromPending_setsPlacedAtAndAppendsHistory() {
        Order order = Order.createPending(
            "idem-key-2",
            null,
            List.of(new Order.OrderLineSpec(1L, 1, new BigDecimal("5.00")))
        );

        Instant confirmedAt = Instant.parse("2026-12-18T18:00:00Z");
        order.confirm(confirmedAt);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(order.getPlacedAt()).isEqualTo(confirmedAt);
        assertThat(order.getStatusHistory()).hasSize(2);
        assertThat(order.getStatusHistory().get(1).getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(order.getStatusHistory().get(1).getReason()).isEqualTo("STOCK_RESERVED");
    }

    @Test
    void cancel_fromPending_setsCancelledAndAppendsHistory() {
        Order order = Order.createPending(
            "idem-key-3",
            null,
            List.of(new Order.OrderLineSpec(1L, 1, new BigDecimal("5.00")))
        );

        order.cancel("REJECTED:insufficient_stock:product_id=1");

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(order.getPlacedAt()).isNull();
        assertThat(order.getStatusHistory()).hasSize(2);
        assertThat(order.getStatusHistory().get(1).getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(order.getStatusHistory().get(1).getReason()).isEqualTo("REJECTED:insufficient_stock:product_id=1");
    }

    @Test
    void illegalTransitions_throwConflictException() {
        Order confirmed = Order.createPending(
            "idem-key-4",
            null,
            List.of(new Order.OrderLineSpec(1L, 1, new BigDecimal("5.00")))
        );
        confirmed.confirm(Instant.now());

        assertThatThrownBy(() -> confirmed.confirm(Instant.now()))
            .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> confirmed.cancel("late cancel"))
            .isInstanceOf(ConflictException.class);

        Order cancelled = Order.createPending(
            "idem-key-5",
            null,
            List.of(new Order.OrderLineSpec(1L, 1, new BigDecimal("5.00")))
        );
        cancelled.cancel("rejected");

        assertThatThrownBy(() -> cancelled.confirm(Instant.now()))
            .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> cancelled.cancel("double cancel"))
            .isInstanceOf(ConflictException.class);
    }

    @Test
    void createPending_rejectsTotalAmountExceedingStoragePrecision() {
        BigDecimal maxPrice = new BigDecimal("99999999.99");
        assertThatThrownBy(() -> Order.createPending(
            "idem-key-overflow",
            1L,
            List.of(
                new Order.OrderLineSpec(1L, 99, maxPrice),
                new Order.OrderLineSpec(2L, 99, maxPrice)
            )
        )).isInstanceOf(BadRequestException.class);
    }
}
