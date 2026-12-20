package com.hassan.GrocerFlow;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StockReservationTests extends IntegrationTestSupport {

    @Test
    void placeOrder_partialMultiLineInsufficientStock_rollsBackAllAndPreservesCart() throws Exception {
        AuthSession customer = registerCustomer("res1@grocerflow.local", "res_one", DEFAULT_PASSWORD, "Res One");
        long catId = createCategory("Pantry");
        long pastaId = createProduct(catId, "PASTA-001", "Penne Pasta", "2.00");
        long oilId = createProduct(catId, "OIL-001", "Olive Oil", "8.00");
        assertThat(pastaId).isLessThan(oilId);
        initializeStock(pastaId, 10);
        initializeStock(oilId, 2);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, pastaId, 3);
        addItem(customer.token(), cartId, oilId, 5);

        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(cartId, UUID.randomUUID())))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.title").value("Conflict"))
            .andExpect(jsonPath("$.detail").value("Insufficient stock for product " + oilId))
            .andExpect(jsonPath("$.detail").value(not(containsString("available"))));

        mockMvc.perform(get("/api/v1/inventory/{productId}", pastaId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(10))
            .andExpect(jsonPath("$.version").value(0));

        mockMvc.perform(get("/api/v1/inventory/{productId}", oilId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(2))
            .andExpect(jsonPath("$.version").value(0));

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM stock_movements WHERE type = 'OUT'", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM order_items", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM order_status_history", Integer.class)).isZero();

        assertLedgerInvariant(pastaId, 10);
        assertLedgerInvariant(oilId, 2);

        mockMvc.perform(get("/api/v1/carts/{cartId}", cartId)
                .with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(2)));
    }

    @Test
    void placeOrder_uninitializedStock_returns409AndPreservesCart() throws Exception {
        AuthSession customer = registerCustomer("res2@grocerflow.local", "res_two", DEFAULT_PASSWORD, "Res Two");
        long catId = createCategory("Bakery");
        long bagelId = createProduct(catId, "BAGEL-001", "Sesame Bagel", "1.80");

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, bagelId, 1);

        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(cartId, UUID.randomUUID())))
            .andExpect(status().isConflict());

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class)).isZero();

        mockMvc.perform(get("/api/v1/carts/{cartId}", cartId)
                .with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    void placeOrder_retryAfterRestock_succeedsWithSameCartAndIdempotencyKey() throws Exception {
        String admin = adminToken();
        AuthSession customer = registerCustomer("res3@grocerflow.local", "res_three", DEFAULT_PASSWORD, "Res Three");
        long catId = createCategory("Produce");
        long avocadoId = createProduct(catId, "AVO-001", "Avocado", "1.50");
        initializeStock(avocadoId, 2);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, avocadoId, 5);
        String idempotencyKey = UUID.randomUUID().toString();
        String payload = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cartId, idempotencyKey);

        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content(payload))
            .andExpect(status().isConflict());

        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", avocadoId)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "IN", "quantityDelta": 5, "reference": "MANUAL:restock"}
                    """))
            .andExpect(status().isCreated());

        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content(payload))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andExpect(jsonPath("$.totalAmount").value(7.50));

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class)).isEqualTo(1);
        assertLedgerInvariant(avocadoId, 2);
    }

    @Test
    void placeOrder_failureAfterReservation_rollsBackStockMovementsReservationsAndOrder() throws Exception {
        AuthSession customer = registerCustomer("res4@grocerflow.local", "res_four", DEFAULT_PASSWORD, "Res Four");
        long catId = createCategory("Pantry");
        long oliveOilId = createProduct(catId, "OIL-RB-001", "Olive Oil", "9.50");
        initializeStock(oliveOilId, 10);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, oliveOilId, 3);

        jdbcTemplate.execute("""
            CREATE OR REPLACE FUNCTION fail_confirmed_history() RETURNS TRIGGER AS $$
            BEGIN
                IF NEW.status = 'CONFIRMED' THEN
                    RAISE EXCEPTION 'Simulated post-reservation failure' USING ERRCODE = '23514';
                END IF;
                RETURN NEW;
            END;
            $$ LANGUAGE plpgsql;
            """);
        jdbcTemplate.execute("""
            CREATE TRIGGER trg_fail_confirmed_history
            BEFORE INSERT ON order_status_history
            FOR EACH ROW EXECUTE FUNCTION fail_confirmed_history();
            """);

        try {
            mockMvc.perform(post("/api/v1/orders")
                    .with(bearer(customer.token()))
                    .contentType(APPLICATION_JSON)
                    .content("""
                        {"cartId": "%s", "idempotencyKey": "%s"}
                        """.formatted(cartId, UUID.randomUUID())))
                .andExpect(status().isConflict());
        } finally {
            jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_fail_confirmed_history ON order_status_history");
            jdbcTemplate.execute("DROP FUNCTION IF EXISTS fail_confirmed_history()");
        }

        mockMvc.perform(get("/api/v1/inventory/{productId}", oliveOilId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(10))
            .andExpect(jsonPath("$.version").value(0));

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM stock_movements WHERE type = 'OUT'", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM order_items", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM order_status_history", Integer.class)).isZero();
        assertLedgerInvariant(oliveOilId, 10);

        mockMvc.perform(get("/api/v1/carts/{cartId}", cartId)
                .with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(1)));
    }
}
