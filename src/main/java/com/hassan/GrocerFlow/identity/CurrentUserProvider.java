package com.hassan.GrocerFlow.identity;

import java.util.Optional;

public interface CurrentUserProvider {
    Optional<AuthenticatedUser> findCurrentUser();

    AuthenticatedUser requireCurrentUser();
}
