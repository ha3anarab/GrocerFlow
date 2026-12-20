package com.hassan.GrocerFlow.identity.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "grocerflow.security.jwt")
record JwtProperties(String secret, String issuer, Duration accessTokenTtl) {
}
