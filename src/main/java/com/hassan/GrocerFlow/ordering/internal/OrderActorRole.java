package com.hassan.GrocerFlow.ordering.internal;

import com.hassan.GrocerFlow.identity.Role;
import java.util.Objects;

enum OrderActorRole {
    CUSTOMER,
    ADMIN,
    SYSTEM;

    static OrderActorRole from(Role role) {
        Objects.requireNonNull(role, "User role must not be null");
        return switch (role) {
            case CUSTOMER -> CUSTOMER;
            case ADMIN -> ADMIN;
        };
    }
}
