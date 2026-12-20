package com.hassan.GrocerFlow;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end vertical-slice tests exercising identity, catalog, inventory, and ordering together
 * through the HTTP API against a real PostgreSQL container (D14 / Milestone 1).
 */
class Phase0VerticalSliceE2eTests extends IntegrationTestSupport {

    @Test
    void fullVerticalSlice_adminCatalogSetupCustomerCheckoutIdempotentReplayAndLedgerAudit() throws Exception {
        String admin = adminToken();

        // 1. Admin creates category, products, initial stock, and a manual restock movement
        long dairyId = createCategory("Dairy");
        long milkId = createProduct(dairyId, "MILK-E2E", "Whole Milk 1L", "2.50");
        long yogurtId = createProduct(dairyId, "YOGURT-E2E", "Greek Yogurt", "4.00");
        initializeStock(milkId, 5);
        initializeStock(yogurtId, 2);

        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", milkId)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "IN", "quantityDelta": 3, "reference": "MANUAL:restock"}
                    """))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.quantityDelta").value(3));

        // 2. Unauthenticated shopper can browse public catalog and live stock
        mockMvc.perform(get("/api/v1/categories"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[*].name", hasItem("Dairy")));

        mockMvc.perform(get("/api/v1/products"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)));

        mockMvc.perform(get("/api/v1/inventory/{productId}", milkId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(8));

        // 3. Customer registers and verifies /api/v1/auth/me
        AuthSession customer = registerCustomer("e2e@grocerflow.local", "e2e_shopper", DEFAULT_PASSWORD, "E2E Shopper");
        mockMvc.perform(get("/api/v1/auth/me").with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.email").value("e2e@grocerflow.local"))
            .andExpect(jsonPath("$.role").value("CUSTOMER"));

        // 4. Customer creates cart, adds both products, and updates milk quantity 2 -> 3
        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, milkId, 2);
        addItem(customer.token(), cartId, yogurtId, 1);

        mockMvc.perform(put("/api/v1/carts/{cartId}/items/{productId}", cartId, milkId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"quantity": 3}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.subtotal").value(11.50));

        // 5. Admin updates milk price before checkout (SKU remains immutable)
        mockMvc.perform(put("/api/v1/products/{id}", milkId)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "categoryId": %d,
                      "name": "Whole Milk 1L",
                      "unitPrice": 3.00
                    }
                    """.formatted(dairyId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.sku").value("MILK-E2E"))
            .andExpect(jsonPath("$.unitPrice").value(3.00));

        // 6. Customer places order -> 201 CONFIRMED with live price snapshot (3*3.00 + 1*4.00 = 13.00)
        String idempotencyKey = UUID.randomUUID().toString();
        MvcResult placed = mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(cartId, idempotencyKey)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andExpect(jsonPath("$.totalAmount").value(13.00))
            .andExpect(jsonPath("$.customerId").value(customer.userId()))
            .andExpect(jsonPath("$.statusHistory", hasSize(2)))
            .andExpect(jsonPath("$.statusHistory[0].status").value("PENDING"))
            .andExpect(jsonPath("$.statusHistory[0].reason").value("ORDER_CREATED"))
            .andExpect(jsonPath("$.statusHistory[1].status").value("CONFIRMED"))
            .andExpect(jsonPath("$.statusHistory[1].reason").value("STOCK_RESERVED"))
            .andReturn();

        String orderId = JsonPath.read(placed.getResponse().getContentAsString(), "$.id");

        mockMvc.perform(get("/api/v1/carts/{cartId}", cartId).with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(0)));

        // 7. Idempotent replay with the same key returns 200 OK and identical order (no double deduction)
        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(cartId, idempotencyKey)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(orderId))
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andExpect(jsonPath("$.totalAmount").value(13.00));

        // 8. Verify customer order reads & admin movement/reservation/ledger audit trail
        mockMvc.perform(get("/api/v1/orders").with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1)))
            .andExpect(jsonPath("$[0].id").value(orderId));

        mockMvc.perform(get("/api/v1/orders/{orderId}", orderId).with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.totalAmount").value(13.00));

        mockMvc.perform(get("/api/v1/orders/{orderId}/history", orderId).with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)));

        mockMvc.perform(get("/api/v1/inventory/{productId}/movements", milkId).with(bearer(admin)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(3)))
            .andExpect(jsonPath("$[0].reference").value("ORDER:" + orderId))
            .andExpect(jsonPath("$[1].reference").value("MANUAL:restock"))
            .andExpect(jsonPath("$[2].reference").value("INIT:MILK-E2E"));

        List<Map<String, Object>> reservations = jdbcTemplate.queryForList(
            "SELECT product_id, quantity, status FROM reservations WHERE order_id = ?::uuid ORDER BY product_id",
            orderId
        );
        assertThat(reservations).hasSize(2);
        assertThat(reservations.get(0).get("status")).isEqualTo("ACTIVE");
        assertThat(reservations.get(0).get("quantity")).isEqualTo(3);
        assertThat(reservations.get(1).get("status")).isEqualTo("ACTIVE");
        assertThat(reservations.get(1).get("quantity")).isEqualTo(1);

        assertLedgerInvariant(milkId, 5);
        assertLedgerInvariant(yogurtId, 1);
    }

    @Test
    void multiCustomerLastUnitContention_loserRecoversAfterAdminRestockWithSameCartAndKey() throws Exception {
        String admin = adminToken();
        long bakeryId = createCategory("Bakery");
        long croissantId = createProduct(bakeryId, "CROISSANT-E2E", "Butter Croissant", "2.75");
        initializeStock(croissantId, 1);

        AuthSession alice = registerCustomer("alice-e2e@grocerflow.local", "alice_e2e", DEFAULT_PASSWORD, "Alice E2E");
        AuthSession bob = registerCustomer("bob-e2e@grocerflow.local", "bob_e2e", DEFAULT_PASSWORD, "Bob E2E");

        String aliceCart = createCart(alice.token());
        String bobCart = createCart(bob.token());
        addItem(alice.token(), aliceCart, croissantId, 1);
        addItem(bob.token(), bobCart, croissantId, 1);

        String aliceKey = UUID.randomUUID().toString();
        String bobKey = UUID.randomUUID().toString();

        List<MvcResult> results = runConcurrently(
            () -> placeOrderRaw(alice.token(), aliceCart, aliceKey),
            () -> placeOrderRaw(bob.token(), bobCart, bobKey)
        );

        List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).sorted().toList();
        assertThat(statuses).containsExactly(201, 409);

        boolean aliceWon = results.get(0).getResponse().getStatus() == 201;
        AuthSession winner = aliceWon ? alice : bob;
        String winnerCart = aliceWon ? aliceCart : bobCart;
        AuthSession loser = aliceWon ? bob : alice;
        String loserCart = aliceWon ? bobCart : aliceCart;
        String loserKey = aliceWon ? bobKey : aliceKey;

        // Winner's cart cleared; loser's cart preserved; stock exhausted
        mockMvc.perform(get("/api/v1/carts/{cartId}", winnerCart).with(bearer(winner.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(0)));

        mockMvc.perform(get("/api/v1/carts/{cartId}", loserCart).with(bearer(loser.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(1)));

        assertLedgerInvariant(croissantId, 0);

        // Admin restocks +2 units
        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", croissantId)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "IN", "quantityDelta": 2, "reference": "MANUAL:baker-batch-2"}
                    """))
            .andExpect(status().isCreated());

        // Loser retries with the SAME cart and SAME idempotency key -> succeeds cleanly
        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(loser.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(loserCart, loserKey)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andExpect(jsonPath("$.totalAmount").value(2.75));

        mockMvc.perform(get("/api/v1/carts/{cartId}", loserCart).with(bearer(loser.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(0)));

        // Final visibility & ledger invariants
        mockMvc.perform(get("/api/v1/orders").with(bearer(alice.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1)));
        mockMvc.perform(get("/api/v1/orders").with(bearer(bob.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1)));
        mockMvc.perform(get("/api/v1/orders").with(bearer(admin)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)));

        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM reservations WHERE status = 'ACTIVE'",
            Integer.class
        )).isEqualTo(2);
        assertLedgerInvariant(croissantId, 1);
    }
}
