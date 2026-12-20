package com.hassan.GrocerFlow.inventory.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hassan.GrocerFlow.shared.ConflictException;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ReservationTests {

    @Test
    void createActive_setsActiveStatusAndNullReleasedAt() {
        UUID orderId = UUID.randomUUID();

        Reservation reservation = Reservation.createActive(orderId, 10L, 3);

        assertThat(reservation.getOrderId()).isEqualTo(orderId);
        assertThat(reservation.getProductId()).isEqualTo(10L);
        assertThat(reservation.getQuantity()).isEqualTo(3);
        assertThat(reservation.getStatus()).isEqualTo(ReservationStatus.ACTIVE);
        assertThat(reservation.getReleasedAt()).isNull();
    }

    @Test
    void release_fromActive_setsReleasedAndTimestamp() {
        Reservation reservation = Reservation.createActive(UUID.randomUUID(), 10L, 2);
        Instant releasedAt = Instant.parse("2026-12-20T12:00:00Z");

        reservation.release(releasedAt);

        assertThat(reservation.getStatus()).isEqualTo(ReservationStatus.RELEASED);
        assertThat(reservation.getReleasedAt()).isEqualTo(releasedAt);
    }

    @Test
    void release_whenAlreadyReleased_throwsConflictException() {
        Reservation reservation = Reservation.createActive(UUID.randomUUID(), 10L, 2);
        reservation.release(Instant.now());

        assertThatThrownBy(() -> reservation.release(Instant.now()))
            .isInstanceOf(ConflictException.class);
    }

    @Test
    void createActive_invalidArguments_throwExceptions() {
        UUID orderId = UUID.randomUUID();

        assertThatThrownBy(() -> Reservation.createActive(null, 10L, 1))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Reservation.createActive(orderId, null, 1))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> Reservation.createActive(orderId, 10L, 0))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Reservation.createActive(orderId, 10L, -3))
            .isInstanceOf(IllegalArgumentException.class);
    }
}
