package com.hassan.GrocerFlow.identity;

public record AuthenticatedUser(Long id, String username, String email, Role role) {
    public boolean isAdmin() {
        return role == Role.ADMIN;
    }
}
