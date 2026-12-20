package com.hassan.GrocerFlow.identity.internal;

import com.hassan.GrocerFlow.identity.AuthenticatedUser;
import com.hassan.GrocerFlow.identity.Role;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
class JwtToAuthenticationConverter implements Converter<Jwt, AbstractAuthenticationToken> {

    @Override
    public AbstractAuthenticationToken convert(Jwt jwt) {
        String subject = jwt.getSubject();
        String username = jwt.getClaimAsString("username");
        String email = jwt.getClaimAsString("email");
        String roleClaim = jwt.getClaimAsString("role");

        if (isBlank(subject) || isBlank(username) || isBlank(email) || isBlank(roleClaim)) {
            throw new BadCredentialsException("Invalid authentication token claims");
        }

        long userId;
        try {
            userId = Long.parseLong(subject);
        } catch (NumberFormatException ex) {
            throw new BadCredentialsException("Invalid authentication token claims", ex);
        }
        if (userId <= 0) {
            throw new BadCredentialsException("Invalid authentication token claims");
        }

        Role role;
        try {
            role = Role.valueOf(roleClaim);
        } catch (IllegalArgumentException ex) {
            throw new BadCredentialsException("Invalid authentication token claims", ex);
        }

        AuthenticatedUser principal = new AuthenticatedUser(userId, username, email, role);
        return UsernamePasswordAuthenticationToken.authenticated(
            principal,
            jwt,
            List.of(new SimpleGrantedAuthority(role.authority()))
        );
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
