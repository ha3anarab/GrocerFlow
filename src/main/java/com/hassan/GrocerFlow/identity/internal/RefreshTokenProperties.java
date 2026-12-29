package com.hassan.GrocerFlow.identity.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "grocerflow.security.refresh-token")
record RefreshTokenProperties(Duration ttl) {

    RefreshTokenProperties {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("grocerflow.security.refresh-token.ttl must be positive");
        }
    }
}
