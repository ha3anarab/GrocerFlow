package com.hassan.GrocerFlow.identity.internal;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

@Configuration
@EnableWebSecurity
@EnableConfigurationProperties({JwtProperties.class, RefreshTokenProperties.class})
class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);
    private static final int MIN_SECRET_BYTES = 32;
    private static final String DEV_DEFAULT_SECRET =
        "dev-only-grocerflow-jwt-secret-change-in-production-32bytes-min";

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    SecretKey jwtSecretKey(JwtProperties jwtProperties) {
        String secret = jwtProperties.secret();
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("grocerflow.security.jwt.secret must not be blank");
        }
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        if (keyBytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException(
                "grocerflow.security.jwt.secret must be at least " + MIN_SECRET_BYTES + " UTF-8 bytes"
            );
        }
        if (DEV_DEFAULT_SECRET.equals(secret)) {
            log.warn("Using default development JWT secret. Set GROCERFLOW_JWT_SECRET in production.");
        }
        return new SecretKeySpec(keyBytes, "HmacSHA256");
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey jwtSecretKey, JwtProperties jwtProperties) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(jwtSecretKey)
            .macAlgorithm(MacAlgorithm.HS256)
            .build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(jwtProperties.issuer()));
        return decoder;
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKey jwtSecretKey) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(jwtSecretKey));
    }

    @Bean
    SecurityFilterChain securityFilterChain(
        HttpSecurity http,
        JwtToAuthenticationConverter jwtToAuthenticationConverter,
        ProblemDetailSecurityHandlers securityHandlers
    ) throws Exception {
        return http
            .csrf(AbstractHttpConfigurer::disable)
            .httpBasic(AbstractHttpConfigurer::disable)
            .formLogin(AbstractHttpConfigurer::disable)
            .logout(AbstractHttpConfigurer::disable)
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint(securityHandlers)
                .accessDeniedHandler(securityHandlers)
            )
            .oauth2ResourceServer(oauth2 -> oauth2
                .authenticationEntryPoint(securityHandlers)
                .accessDeniedHandler(securityHandlers)
                .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtToAuthenticationConverter))
            )
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/auth/register", "/api/v1/auth/login").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/v1/auth/me").authenticated()

                .requestMatchers(HttpMethod.GET, "/api/v1/categories").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/categories").hasRole("ADMIN")
                .requestMatchers(HttpMethod.PUT, "/api/v1/categories/*").hasRole("ADMIN")

                .requestMatchers(HttpMethod.GET, "/api/v1/products", "/api/v1/products/*").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/v1/products").hasRole("ADMIN")
                .requestMatchers(HttpMethod.PUT, "/api/v1/products/*").hasRole("ADMIN")
                .requestMatchers(
                    HttpMethod.PATCH,
                    "/api/v1/products/*/activate",
                    "/api/v1/products/*/deactivate"
                ).hasRole("ADMIN")

                // Inventory movement & init rules MUST precede GET /api/v1/inventory/*
                .requestMatchers(HttpMethod.GET, "/api/v1/inventory/*/movements").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/v1/inventory/*/movements").hasRole("ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/v1/inventory").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/v1/inventory/*").permitAll()

                .requestMatchers("/api/v1/carts", "/api/v1/carts/**").hasAnyRole("CUSTOMER", "ADMIN")
                .requestMatchers(HttpMethod.POST, "/api/v1/orders/*/transition").hasRole("ADMIN")
                .requestMatchers("/api/v1/orders", "/api/v1/orders/**").hasAnyRole("CUSTOMER", "ADMIN")

                .anyRequest().authenticated()
            )
            .build();
    }
}
