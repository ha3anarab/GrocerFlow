package com.hassan.GrocerFlow.identity.internal;

import com.hassan.GrocerFlow.identity.AuthenticatedUser;
import com.hassan.GrocerFlow.identity.CurrentUserProvider;
import com.hassan.GrocerFlow.shared.UnauthorizedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
class SecurityContextCurrentUserProvider implements CurrentUserProvider {

    @Override
    public Optional<AuthenticatedUser> findCurrentUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof AuthenticatedUser user) {
            return Optional.of(user);
        }
        return Optional.empty();
    }

    @Override
    public AuthenticatedUser requireCurrentUser() {
        return findCurrentUser().orElseThrow(() -> new UnauthorizedException("Authentication required"));
    }
}
