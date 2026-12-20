package com.hassan.GrocerFlow.identity.internal;

public record AuthResponse(
    String accessToken,
    String tokenType,
    long expiresIn,
    UserResponse user
) {
    static AuthResponse bearer(JwtService.IssuedToken token, User user) {
        return new AuthResponse(token.accessToken(), "Bearer", token.expiresInSeconds(), UserResponse.from(user));
    }
}
