package com.hassan.GrocerFlow;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SecurityAndValidationApiTests extends IntegrationTestSupport {

    @Test
    void authLifecycle_registerLoginMeAndInvalidCredentials() throws Exception {
        // Register new customer -> always CUSTOMER role, never exposes passwordHash
        MvcResult registered = mockMvc.perform(post("/api/v1/auth/register")
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "email": "Alice@Example.com",
                      "username": "Alice_01",
                      "password": "Password123!",
                      "fullName": "Alice Example",
                      "role": "ADMIN"
                    }
                    """))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.tokenType").value("Bearer"))
            .andExpect(jsonPath("$.accessToken").isNotEmpty())
            .andExpect(jsonPath("$.expiresIn").isNumber())
            .andExpect(jsonPath("$.user.email").value("alice@example.com"))
            .andExpect(jsonPath("$.user.username").value("alice_01"))
            .andExpect(jsonPath("$.user.fullName").value("Alice Example"))
            .andExpect(jsonPath("$.user.role").value("CUSTOMER"))
            .andExpect(jsonPath("$.user.passwordHash").doesNotExist())
            .andExpect(jsonPath("$.user.password").doesNotExist())
            .andReturn();

        String token = JsonPath.read(registered.getResponse().getContentAsString(), "$.accessToken");

        // Duplicate email (case-insensitive) -> 409
        mockMvc.perform(post("/api/v1/auth/register")
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "email": "ALICE@example.com",
                      "username": "alice_two",
                      "password": "Password123!",
                      "fullName": "Alice Two"
                    }
                    """))
            .andExpect(status().isConflict());

        // Duplicate username (case-insensitive) -> 409
        mockMvc.perform(post("/api/v1/auth/register")
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "email": "alice2@example.com",
                      "username": "ALICE_01",
                      "password": "Password123!",
                      "fullName": "Alice Two"
                    }
                    """))
            .andExpect(status().isConflict());

        // Login by email & username -> 200
        mockMvc.perform(post("/api/v1/auth/login")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"identifier": "alice@example.com", "password": "Password123!"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.accessToken").isNotEmpty())
            .andExpect(jsonPath("$.user.role").value("CUSTOMER"));

        mockMvc.perform(post("/api/v1/auth/login")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"identifier": "alice_01", "password": "Password123!"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.user.username").value("alice_01"));

        // Wrong password and unknown user return identical 401 ProblemDetail (no user enumeration)
        MvcResult wrongPass = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"identifier": "alice@example.com", "password": "WrongPassword!"}
                    """))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.title").value("Unauthorized"))
            .andExpect(jsonPath("$.detail").value("Invalid credentials"))
            .andReturn();

        MvcResult unknownUser = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"identifier": "ghost@example.com", "password": "WrongPassword!"}
                    """))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.title").value("Unauthorized"))
            .andExpect(jsonPath("$.detail").value("Invalid credentials"))
            .andReturn();

        assertThat((String) JsonPath.read(wrongPass.getResponse().getContentAsString(), "$.detail"))
            .isEqualTo(JsonPath.read(unknownUser.getResponse().getContentAsString(), "$.detail"));

        // /api/v1/auth/me with valid token -> 200
        mockMvc.perform(get("/api/v1/auth/me").with(bearer(token)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.email").value("alice@example.com"))
            .andExpect(jsonPath("$.role").value("CUSTOMER"))
            .andExpect(jsonPath("$.passwordHash").doesNotExist());

        // /api/v1/auth/me without / malformed / tampered token -> 401 ProblemDetail
        mockMvc.perform(get("/api/v1/auth/me"))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.title").value("Unauthorized"));

        mockMvc.perform(get("/api/v1/auth/me").with(bearer("not-a-valid-jwt")))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(get("/api/v1/auth/me").with(bearer(token + "tampered")))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void publicEndpointsWorkWithoutAuth_andProtectedEndpointsRequireAuth() throws Exception {
        long catId = createCategory("Produce");
        long productId = createProduct(catId, "APPLE-PUB", "Gala Apple", "2.10");
        initializeStock(productId, 10);

        // Public endpoints
        mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/categories")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/products")).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/products/{id}", productId)).andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/inventory/{productId}", productId)).andExpect(status().isOk());

        // Unauthenticated access to protected endpoints -> 401 ProblemDetail
        mockMvc.perform(post("/api/v1/carts"))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(get("/api/v1/orders"))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", UUID.randomUUID()))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", UUID.randomUUID())
                .header("If-Match", "\"1\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 1}]}
                    """.formatted(productId)))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", UUID.randomUUID())
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "PICKING"}
                    """))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(post("/api/v1/categories")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"name": "Unauthorized Cat"}
                    """))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(post("/api/v1/products")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"categoryId": %d, "sku": "NOAUTH", "name": "No Auth", "unitPrice": 1.00}
                    """.formatted(catId)))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(post("/api/v1/inventory")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "initialQuantity": 5}
                    """.formatted(productId)))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(get("/api/v1/inventory/{productId}/movements", productId))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", productId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "IN", "quantityDelta": 5}
                    """))
            .andExpect(status().isUnauthorized())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void rbac_customerForbiddenOnAdminEndpoints() throws Exception {
        long catId = createCategory("Bakery");
        long productId = createProduct(catId, "BREAD-RBAC", "Rye Bread", "3.00");
        initializeStock(productId, 10);

        AuthSession customer = registerCustomer("rbac@grocerflow.local", "rbac_cust", DEFAULT_PASSWORD, "RBAC Customer");

        mockMvc.perform(post("/api/v1/categories")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"name": "Forbidden"}
                    """))
            .andExpect(status().isForbidden())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.title").value("Forbidden"));

        mockMvc.perform(put("/api/v1/categories/{id}", catId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"name": "Hacked"}
                    """))
            .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/products")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"categoryId": %d, "sku": "HACK-1", "name": "Hacked", "unitPrice": 0.01}
                    """.formatted(catId)))
            .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/v1/products/{id}", productId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"categoryId": %d, "name": "Hacked", "unitPrice": 0.01}
                    """.formatted(catId)))
            .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/v1/products/{id}/deactivate", productId)
                .with(bearer(customer.token())))
            .andExpect(status().isForbidden());

        mockMvc.perform(patch("/api/v1/products/{id}/activate", productId)
                .with(bearer(customer.token())))
            .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/inventory")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "initialQuantity": 99}
                    """.formatted(productId)))
            .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/inventory/{productId}/movements", productId)
                .with(bearer(customer.token())))
            .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", productId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "IN", "quantityDelta": 100}
                    """))
            .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", UUID.randomUUID())
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "PICKING"}
                    """))
            .andExpect(status().isForbidden())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void ownership_preventsIdorAcrossCartsOrdersAndIdempotencyKeysAndIgnoresSpoofedCustomerId() throws Exception {
        String admin = adminToken();
        AuthSession alice = registerCustomer("alice-own@grocerflow.local", "alice_own", DEFAULT_PASSWORD, "Alice Own");
        AuthSession bob = registerCustomer("bob-own@grocerflow.local", "bob_own", DEFAULT_PASSWORD, "Bob Own");

        long catId = createCategory("Dairy");
        long milkId = createProduct(catId, "MILK-OWN", "Milk", "2.50");
        initializeStock(milkId, 20);

        String aliceCart = createCart(alice.token());
        addItem(alice.token(), aliceCart, milkId, 2);

        // Bob cannot access or mutate Alice's cart
        mockMvc.perform(get("/api/v1/carts/{cartId}", aliceCart).with(bearer(bob.token())))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/carts/{cartId}/items", aliceCart)
                .with(bearer(bob.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "quantity": 1}
                    """.formatted(milkId)))
            .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/v1/carts/{cartId}/items/{productId}", aliceCart, milkId)
                .with(bearer(bob.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"quantity": 5}
                    """))
            .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/v1/carts/{cartId}/items/{productId}", aliceCart, milkId)
                .with(bearer(bob.token())))
            .andExpect(status().isForbidden());

        // Bob cannot check out Alice's cart
        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(bob.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(aliceCart, UUID.randomUUID())))
            .andExpect(status().isForbidden());

        // Spoofed customerId in request body is ignored; order is assigned to Alice
        String aliceKey = UUID.randomUUID().toString();
        MvcResult aliceOrderRes = mockMvc.perform(post("/api/v1/orders")
                .with(bearer(alice.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s", "customerId": 99999}
                    """.formatted(aliceCart, aliceKey)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.customerId").value(alice.userId()))
            .andReturn();

        String aliceOrderId = JsonPath.read(aliceOrderRes.getResponse().getContentAsString(), "$.id");

        // Bob cannot read Alice's order, history, cancel Alice's order, or list Alice's orders
        mockMvc.perform(get("/api/v1/orders/{orderId}", aliceOrderId).with(bearer(bob.token())))
            .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/orders/{orderId}/history", aliceOrderId).with(bearer(bob.token())))
            .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", aliceOrderId).with(bearer(bob.token())))
            .andExpect(status().isForbidden());
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", aliceOrderId)
                .with(bearer(bob.token()))
                .header("If-Match", "\"1\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 5}]}
                    """.formatted(milkId)))
            .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/orders/{orderId}", aliceOrderId).with(bearer(alice.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andExpect(jsonPath("$.items[0].quantity").value(2));
        assertLedgerInvariant(milkId, 18);
        mockMvc.perform(get("/api/v1/orders")
                .with(bearer(bob.token()))
                .param("customerId", String.valueOf(alice.userId())))
            .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/orders").with(bearer(bob.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(0)));

        // Bob cannot replay Alice's order using Alice's idempotencyKey -> 409 (no data leak)
        String bobCart = createCart(bob.token());
        addItem(bob.token(), bobCart, milkId, 1);
        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(bob.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(bobCart, aliceKey)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.items").doesNotExist());

        // Admin CAN inspect Alice's order and history
        mockMvc.perform(get("/api/v1/orders/{orderId}", aliceOrderId).with(bearer(admin)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.customerId").value(alice.userId()));
        mockMvc.perform(get("/api/v1/orders/{orderId}/history", aliceOrderId).with(bearer(admin)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)));
    }

    @Test
    void validationHardening_rejectsInvalidAuthParamsAndProductFields() throws Exception {
        String admin = adminToken();

        // Invalid registration fields
        mockMvc.perform(post("/api/v1/auth/register")
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "email": "not-an-email",
                      "username": "a!",
                      "password": "short",
                      "fullName": "A"
                    }
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.email").exists())
            .andExpect(jsonPath("$.fields.username").exists())
            .andExpect(jsonPath("$.fields.password").exists())
            .andExpect(jsonPath("$.fields.fullName").exists());

        // Password > 72 chars (BCrypt limit)
        mockMvc.perform(post("/api/v1/auth/register")
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "email": "longpw@example.com",
                      "username": "longpw",
                      "password": "%s",
                      "fullName": "Long Password"
                    }
                    """.formatted("a".repeat(73))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.password").exists());

        // Invalid path/query parameters (@Positive -> HandlerMethodValidationException -> 400 ProblemDetail)
        mockMvc.perform(get("/api/v1/products/0"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.title").value("Validation Error"))
            .andExpect(jsonPath("$.fields.id").exists());

        mockMvc.perform(get("/api/v1/products/-1"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.id").exists());

        mockMvc.perform(get("/api/v1/products").param("categoryId", "0"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.categoryId").exists());

        mockMvc.perform(get("/api/v1/inventory/0"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.productId").exists());

        // Invalid product precision & SKU pattern
        long catId = createCategory("Pantry");
        mockMvc.perform(post("/api/v1/products")
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "categoryId": %d,
                      "sku": "BAD SKU!",
                      "name": "Bad Precision",
                      "unitPrice": 1.999
                    }
                    """.formatted(catId)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.sku").exists())
            .andExpect(jsonPath("$.fields.unitPrice").exists());
    }
}
