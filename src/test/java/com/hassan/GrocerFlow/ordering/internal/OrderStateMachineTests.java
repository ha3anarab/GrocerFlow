package com.hassan.GrocerFlow.ordering.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hassan.GrocerFlow.identity.AuthenticatedUser;
import com.hassan.GrocerFlow.identity.Role;
import com.hassan.GrocerFlow.shared.BadRequestException;
import com.hassan.GrocerFlow.shared.ConflictException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class OrderStateMachineTests {

    private static final OrderActor CUSTOMER = OrderActor.customer(42L);
    private static final OrderActor ADMIN = OrderActor.admin(99L);
    private static final OrderActor SYSTEM = OrderActor.system();

    private static Order newPendingOrder(String idempotencyKey) {
        return Order.createPending(
            idempotencyKey,
            CUSTOMER.id(),
            List.of(new Order.OrderLineSpec(1L, 1, new BigDecimal("5.00"))),
            CUSTOMER
        );
    }

    private static Order newConfirmedOrder(String idempotencyKey) {
        Order order = newPendingOrder(idempotencyKey);
        order.confirm(Instant.parse("2026-12-26T10:00:00Z"), SYSTEM);
        return order;
    }

    private static Order orderInStatus(String idempotencyKey, OrderStatus target) {
        Order order = newPendingOrder(idempotencyKey);
        if (target == OrderStatus.PENDING) {
            return order;
        }
        if (target == OrderStatus.CANCELLED) {
            order.cancel("Cancelled for test", SYSTEM);
            return order;
        }
        order.confirm(Instant.parse("2026-12-26T10:00:00Z"), SYSTEM);
        if (target == OrderStatus.CONFIRMED) {
            return order;
        }
        order.transitionTo(OrderStatus.PICKING, "Started picking", ADMIN);
        if (target == OrderStatus.PICKING) {
            return order;
        }
        order.transitionTo(OrderStatus.PACKED, "Packed in crate", ADMIN);
        if (target == OrderStatus.PACKED) {
            return order;
        }
        order.transitionTo(OrderStatus.OUT_FOR_DELIVERY, "Handed to runner", ADMIN);
        if (target == OrderStatus.OUT_FOR_DELIVERY) {
            return order;
        }
        order.transitionTo(OrderStatus.DELIVERED, "Delivered at door", ADMIN);
        return order;
    }

    @Test
    void createPending_computesTotalAndRecordsInitialActorAudit() {
        Order order = Order.createPending(
            "idem-key-1",
            42L,
            List.of(
                new Order.OrderLineSpec(1L, 2, new BigDecimal("3.50")),
                new Order.OrderLineSpec(2L, 3, new BigDecimal("1.25"))
            ),
            CUSTOMER
        );

        assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(order.getPlacedAt()).isNull();
        assertThat(order.getTotalAmount()).isEqualByComparingTo("10.75");
        assertThat(order.getItems()).hasSize(2);
        assertThat(order.getStatusHistory()).hasSize(1);

        OrderStatusHistory initial = order.getStatusHistory().get(0);
        assertThat(initial.getStatus()).isEqualTo(OrderStatus.PENDING);
        assertThat(initial.getReason()).isEqualTo("ORDER_CREATED");
        assertThat(initial.getActorId()).isEqualTo(42L);
        assertThat(initial.getActorRole()).isEqualTo(OrderActorRole.CUSTOMER);
    }

    @Test
    void confirm_fromPending_setsPlacedAtAndRecordsSystemActor() {
        Order order = newPendingOrder("idem-key-2");

        Instant confirmedAt = Instant.parse("2026-12-18T18:00:00Z");
        order.confirm(confirmedAt, SYSTEM);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(order.getPlacedAt()).isEqualTo(confirmedAt);
        assertThat(order.getUpdatedAt()).isNotNull();
        assertThat(order.getStatusHistory()).hasSize(2);

        OrderStatusHistory confirmed = order.getStatusHistory().get(1);
        assertThat(confirmed.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(confirmed.getReason()).isEqualTo("STOCK_RESERVED");
        assertThat(confirmed.getActorId()).isNull();
        assertThat(confirmed.getActorRole()).isEqualTo(OrderActorRole.SYSTEM);
    }

    @Test
    void fullForwardLifecycle_recordsEveryTransitionWithActorAudit() {
        Order order = newPendingOrder("idem-key-full");
        Instant confirmedAt = Instant.parse("2026-12-26T09:00:00Z");

        order.confirm(confirmedAt, SYSTEM);
        order.transitionTo(OrderStatus.PICKING, "Warehouse started picking", ADMIN);
        order.transitionTo(OrderStatus.PACKED, "Order packed", ADMIN);
        order.transitionTo(OrderStatus.OUT_FOR_DELIVERY, "Driver departed", ADMIN);
        order.transitionTo(OrderStatus.DELIVERED, null, ADMIN);

        assertThat(order.getStatus()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(order.getStatus().isTerminal()).isTrue();
        assertThat(order.getStatusHistory()).hasSize(6);

        assertThat(order.getStatusHistory())
            .extracting(OrderStatusHistory::getStatus)
            .containsExactly(
                OrderStatus.PENDING,
                OrderStatus.CONFIRMED,
                OrderStatus.PICKING,
                OrderStatus.PACKED,
                OrderStatus.OUT_FOR_DELIVERY,
                OrderStatus.DELIVERED
            );

        assertThat(order.getStatusHistory())
            .extracting(OrderStatusHistory::getActorRole)
            .containsExactly(
                OrderActorRole.CUSTOMER,
                OrderActorRole.SYSTEM,
                OrderActorRole.ADMIN,
                OrderActorRole.ADMIN,
                OrderActorRole.ADMIN,
                OrderActorRole.ADMIN
            );

        assertThat(order.getStatusHistory().get(5).getReason()).isEqualTo("STATUS_TRANSITION:DELIVERED");
        assertThat(order.getStatusHistory().get(5).getActorId()).isEqualTo(99L);
    }

    @Test
    void cancel_fromConfirmed_allowedForCustomerAndAdmin() {
        Order customerOrder = newConfirmedOrder("idem-key-c1");
        customerOrder.cancel("Changed my mind", CUSTOMER);

        assertThat(customerOrder.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        OrderStatusHistory lastCustomer = customerOrder.getStatusHistory().get(2);
        assertThat(lastCustomer.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(lastCustomer.getReason()).isEqualTo("Changed my mind");
        assertThat(lastCustomer.getActorId()).isEqualTo(42L);
        assertThat(lastCustomer.getActorRole()).isEqualTo(OrderActorRole.CUSTOMER);

        Order adminOrder = newConfirmedOrder("idem-key-c2");
        adminOrder.cancel("Out of delivery capacity", ADMIN);

        assertThat(adminOrder.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        OrderStatusHistory lastAdmin = adminOrder.getStatusHistory().get(2);
        assertThat(lastAdmin.getActorId()).isEqualTo(99L);
        assertThat(lastAdmin.getActorRole()).isEqualTo(OrderActorRole.ADMIN);
    }

    @Test
    void cancel_fromPending_allowedForAdminAndSystem_rejectedForCustomer() {
        Order adminCancelled = newPendingOrder("idem-key-p1");
        adminCancelled.cancel("Admin aborted", ADMIN);
        assertThat(adminCancelled.getStatus()).isEqualTo(OrderStatus.CANCELLED);

        Order systemCancelled = newPendingOrder("idem-key-p2");
        systemCancelled.cancel("REJECTED:insufficient_stock:product_id=1", SYSTEM);
        assertThat(systemCancelled.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        assertThat(systemCancelled.getPlacedAt()).isNull();
        assertThat(systemCancelled.getStatusHistory().get(1).getActorRole()).isEqualTo(OrderActorRole.SYSTEM);

        Order customerAttempt = newPendingOrder("idem-key-p3");
        assertThatThrownBy(() -> customerAttempt.cancel("Too early", CUSTOMER))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("CONFIRMED");
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"PICKING", "PACKED", "OUT_FOR_DELIVERY", "DELIVERED"})
    void cutoffEnforcement_rejectsCancelAndModifyAfterPickingStarts(OrderStatus status) {
        Order order = orderInStatus("idem-cutoff-" + status, status);

        assertThat(status.isPastCutoff()).isTrue();
        assertThat(status.isCancellable()).isFalse();
        assertThat(status.isModifiable()).isFalse();

        assertThatThrownBy(() -> order.cancel("Too late", CUSTOMER))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("picking has started");

        assertThatThrownBy(order::assertModifiable)
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("picking has started");
    }

    @Test
    void assertModifiable_onlyAllowedInConfirmed() {
        Order confirmed = newConfirmedOrder("idem-mod-ok");
        assertThatCode(confirmed::assertModifiable).doesNotThrowAnyException();

        Order pending = newPendingOrder("idem-mod-pending");
        assertThatThrownBy(pending::assertModifiable)
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("CONFIRMED");

        Order cancelled = orderInStatus("idem-mod-cancelled", OrderStatus.CANCELLED);
        assertThatThrownBy(cancelled::assertModifiable)
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("CONFIRMED");
    }

    @Test
    void illegalTransitions_skippingBackwardSelfAndTerminal_throwConflict() {
        Order pending = newPendingOrder("idem-ill-pending");
        assertThatThrownBy(() -> pending.transitionTo(OrderStatus.PICKING, "skip", ADMIN))
            .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> pending.transitionTo(OrderStatus.CONFIRMED, "wrong method", SYSTEM))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("confirm()");
        assertThatThrownBy(() -> pending.transitionTo(OrderStatus.CANCELLED, "wrong method", ADMIN))
            .isInstanceOf(ConflictException.class)
            .hasMessageContaining("cancel()");

        Order confirmed = newConfirmedOrder("idem-ill-confirmed");
        assertThatThrownBy(() -> confirmed.confirm(Instant.now(), SYSTEM))
            .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> confirmed.transitionTo(OrderStatus.PACKED, "skip picking", ADMIN))
            .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> confirmed.transitionTo(OrderStatus.PENDING, "backward", ADMIN))
            .isInstanceOf(ConflictException.class);

        Order packed = orderInStatus("idem-ill-packed", OrderStatus.PACKED);
        assertThatThrownBy(() -> packed.transitionTo(OrderStatus.PICKING, "backward", ADMIN))
            .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> packed.transitionTo(OrderStatus.PACKED, "self", ADMIN))
            .isInstanceOf(ConflictException.class);

        Order delivered = orderInStatus("idem-ill-delivered", OrderStatus.DELIVERED);
        assertThatThrownBy(() -> delivered.transitionTo(OrderStatus.OUT_FOR_DELIVERY, "backward", ADMIN))
            .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> delivered.cancel("late cancel", ADMIN))
            .isInstanceOf(ConflictException.class);

        Order cancelled = orderInStatus("idem-ill-cancelled", OrderStatus.CANCELLED);
        assertThatThrownBy(() -> cancelled.confirm(Instant.now(), SYSTEM))
            .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> cancelled.cancel("double cancel", ADMIN))
            .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> cancelled.transitionTo(OrderStatus.PICKING, "resurrect", ADMIN))
            .isInstanceOf(ConflictException.class);
    }

    @Test
    void orderStatusHelpers_reflectTransitionMatrix() {
        assertThat(OrderStatus.PENDING.canTransitionTo(null)).isFalse();
        assertThat(OrderStatus.PENDING.isCancellable()).isTrue();
        assertThat(OrderStatus.PENDING.isModifiable()).isFalse();
        assertThat(OrderStatus.PENDING.isPastCutoff()).isFalse();
        assertThat(OrderStatus.PENDING.isTerminal()).isFalse();

        assertThat(OrderStatus.CONFIRMED.isCancellable()).isTrue();
        assertThat(OrderStatus.CONFIRMED.isModifiable()).isTrue();
        assertThat(OrderStatus.CONFIRMED.isPastCutoff()).isFalse();
        assertThat(OrderStatus.CONFIRMED.isTerminal()).isFalse();

        assertThat(OrderStatus.DELIVERED.isTerminal()).isTrue();
        assertThat(OrderStatus.CANCELLED.isTerminal()).isTrue();
        assertThat(OrderStatus.CANCELLED.isPastCutoff()).isFalse();
    }

    @Test
    void orderActor_enforcesRoleIdInvariantsAndMapsAuthenticatedUser() {
        assertThatThrownBy(() -> new OrderActor(null, null))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new OrderActor(1L, OrderActorRole.SYSTEM))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("SYSTEM");
        assertThatThrownBy(() -> new OrderActor(null, OrderActorRole.CUSTOMER))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("actorId");
        assertThatThrownBy(() -> new OrderActor(null, OrderActorRole.ADMIN))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("actorId");

        AuthenticatedUser user = new AuthenticatedUser(7L, "alice", "alice@grocerflow.local", Role.CUSTOMER);
        OrderActor actor = OrderActor.of(user);
        assertThat(actor.id()).isEqualTo(7L);
        assertThat(actor.role()).isEqualTo(OrderActorRole.CUSTOMER);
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
            ),
            CUSTOMER
        )).isInstanceOf(BadRequestException.class);
    }

    @Test
    void applyItemModifications_updatesAddsRemovesRecomputesTotalAndAuditsActor() {
        Order order = Order.createPending(
            "idem-key-mod-happy",
            CUSTOMER.id(),
            List.of(
                new Order.OrderLineSpec(1L, 2, new BigDecimal("3.00")),
                new Order.OrderLineSpec(2L, 1, new BigDecimal("5.00"))
            ),
            CUSTOMER
        );
        order.confirm(Instant.parse("2026-12-26T10:00:00Z"), SYSTEM);
        Instant beforeUpdatedAt = order.getUpdatedAt();

        order.applyItemModifications(
            List.of(
                new Order.OrderLineSpec(1L, 3, new BigDecimal("4.00")),
                new Order.OrderLineSpec(3L, 2, new BigDecimal("2.50"))
            ),
            "  Updated basket  ",
            CUSTOMER
        );

        assertThat(order.getTotalAmount()).isEqualByComparingTo("17.00");
        assertThat(order.getUpdatedAt()).isAfter(beforeUpdatedAt);
        assertThat(order.getItems())
            .extracting(OrderItem::getProductId, OrderItem::getQuantity, OrderItem::getUnitPrice)
            .containsExactlyInAnyOrder(
                org.assertj.core.groups.Tuple.tuple(1L, 3, new BigDecimal("4.00")),
                org.assertj.core.groups.Tuple.tuple(3L, 2, new BigDecimal("2.50"))
            );
        assertThat(order.getStatusHistory()).hasSize(3);
        OrderStatusHistory modEntry = order.getStatusHistory().get(2);
        assertThat(modEntry.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(modEntry.getReason()).isEqualTo("Updated basket");
        assertThat(modEntry.getActorId()).isEqualTo(CUSTOMER.id());
        assertThat(modEntry.getActorRole()).isEqualTo(OrderActorRole.CUSTOMER);

        // Blank reason falls back to default
        order.applyItemModifications(
            List.of(new Order.OrderLineSpec(1L, 1, new BigDecimal("4.00"))),
            "   ",
            ADMIN
        );
        assertThat(order.getStatusHistory().get(3).getReason()).isEqualTo("ORDER_ITEMS_MODIFIED");
        assertThat(order.getStatusHistory().get(3).getActorRole()).isEqualTo(OrderActorRole.ADMIN);
    }

    @Test
    void applyItemModifications_rejectsNonConfirmedStatusesAndInvalidLinesWithoutMutating() {
        Order pending = newPendingOrder("idem-mod-stat-pending");
        assertThatThrownBy(() -> pending.applyItemModifications(
            List.of(new Order.OrderLineSpec(1L, 2, new BigDecimal("5.00"))),
            "edit",
            CUSTOMER
        )).isInstanceOf(ConflictException.class);

        for (OrderStatus status : List.of(
            OrderStatus.PICKING,
            OrderStatus.PACKED,
            OrderStatus.OUT_FOR_DELIVERY,
            OrderStatus.DELIVERED,
            OrderStatus.CANCELLED
        )) {
            Order order = orderInStatus("idem-mod-stat-" + status, status);
            assertThatThrownBy(() -> order.applyItemModifications(
                List.of(new Order.OrderLineSpec(1L, 2, new BigDecimal("5.00"))),
                "edit",
                CUSTOMER
            )).isInstanceOf(ConflictException.class);
        }

        Order confirmed = newConfirmedOrder("idem-mod-invalid");
        assertThatThrownBy(() -> confirmed.applyItemModifications(List.of(), "empty", CUSTOMER))
            .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> confirmed.applyItemModifications(
            List.of(
                new Order.OrderLineSpec(1L, 2, new BigDecimal("5.00")),
                new Order.OrderLineSpec(1L, 3, new BigDecimal("5.00"))
            ),
            "dup",
            CUSTOMER
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> confirmed.applyItemModifications(
            List.of(new Order.OrderLineSpec(1L, 0, new BigDecimal("5.00"))),
            "zero qty",
            CUSTOMER
        )).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> confirmed.applyItemModifications(
            List.of(new Order.OrderLineSpec(1L, 100, new BigDecimal("5.00"))),
            "over max qty",
            CUSTOMER
        )).isInstanceOf(BadRequestException.class);
        BigDecimal maxPrice = new BigDecimal("99999999.99");
        assertThatThrownBy(() -> confirmed.applyItemModifications(
            List.of(
                new Order.OrderLineSpec(1L, 99, maxPrice),
                new Order.OrderLineSpec(2L, 99, maxPrice)
            ),
            "overflow total",
            CUSTOMER
        )).isInstanceOf(BadRequestException.class);

        // Existing order state stayed untouched
        assertThat(confirmed.getItems()).hasSize(1);
        assertThat(confirmed.getItems().get(0).getQuantity()).isEqualTo(1);
        assertThat(confirmed.getTotalAmount()).isEqualByComparingTo("5.00");
        assertThat(confirmed.getStatusHistory()).hasSize(2);
    }
}
