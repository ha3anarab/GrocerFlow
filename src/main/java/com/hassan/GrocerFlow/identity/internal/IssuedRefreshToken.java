package com.hassan.GrocerFlow.identity.internal;

import java.time.Instant;
import java.util.UUID;

public record IssuedRefreshToken(Long tokenId, Long userId, UUID familyId, String rawToken, Instant expiresAt) {
}
