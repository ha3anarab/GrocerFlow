package com.hassan.GrocerFlow.ordering.internal;

import java.util.Set;

enum OrderStatus {
    PENDING {
        @Override
        Set<OrderStatus> allowedNextStatuses() {
            return Set.of(CONFIRMED, CANCELLED);
        }
    },
    CONFIRMED {
        @Override
        Set<OrderStatus> allowedNextStatuses() {
            return Set.of(PICKING, CANCELLED);
        }
    },
    PICKING {
        @Override
        Set<OrderStatus> allowedNextStatuses() {
            return Set.of(PACKED);
        }
    },
    PACKED {
        @Override
        Set<OrderStatus> allowedNextStatuses() {
            return Set.of(OUT_FOR_DELIVERY);
        }
    },
    OUT_FOR_DELIVERY {
        @Override
        Set<OrderStatus> allowedNextStatuses() {
            return Set.of(DELIVERED);
        }
    },
    DELIVERED,
    CANCELLED;

    Set<OrderStatus> allowedNextStatuses() {
        return Set.of();
    }

    boolean canTransitionTo(OrderStatus target) {
        return target != null && allowedNextStatuses().contains(target);
    }

    boolean isTerminal() {
        return allowedNextStatuses().isEmpty();
    }

    boolean isCancellable() {
        return canTransitionTo(CANCELLED);
    }

    boolean isModifiable() {
        return this == CONFIRMED;
    }

    boolean isPastCutoff() {
        return this == PICKING || this == PACKED || this == OUT_FOR_DELIVERY || this == DELIVERED;
    }
}
