package com.hassan.GrocerFlow.ordering.internal;

import com.hassan.GrocerFlow.identity.AuthenticatedUser;
import java.util.Objects;

record OrderActor(Long id, OrderActorRole role) {

    OrderActor {
        Objects.requireNonNull(role, "Actor role must not be null");
        if (role == OrderActorRole.SYSTEM && id != null) {
            throw new IllegalArgumentException("SYSTEM actor must not have an actorId");
        }
        if (role != OrderActorRole.SYSTEM && id == null) {
            throw new IllegalArgumentException("Non-SYSTEM actor must have an actorId");
        }
    }

    static OrderActor system() {
        return new OrderActor(null, OrderActorRole.SYSTEM);
    }

    static OrderActor of(AuthenticatedUser user) {
        Objects.requireNonNull(user, "Authenticated user must not be null");
        return new OrderActor(user.id(), OrderActorRole.from(user.role()));
    }

    static OrderActor customer(Long userId) {
        return new OrderActor(userId, OrderActorRole.CUSTOMER);
    }

    static OrderActor admin(Long userId) {
        return new OrderActor(userId, OrderActorRole.ADMIN);
    }
}
