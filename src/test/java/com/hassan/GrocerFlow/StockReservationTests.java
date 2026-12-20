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
        long catId = createCategory("Pantry");
        long pastaId = createProduct(catId, "PASTA-001", "Penne Pasta", "2.00");
        long oilId = createProduct(catId, "OIL-001", "Olive Oil", "8.00");
        // Lines are reserved in productId ASC order: pasta (smaller id) is decremented first and must be
        // rolled back when oil (larger id) fails. Guard the assumption so the test cannot silently degrade.
        assertThat(pastaId).isLessThan(oilId);
        initializeStock(pastaId, 10);
        initializeStock(oilId, 2);

        String cartId = createCart(1L);
        addItem(cartId, pastaId, 3);
        addItem(cartId, oilId, 5);

        mockMvc.perform(post("/api/v1/orders")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(cartId, UUID.randomUUID())))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.title").value("Conflict"))
            .andExpect(jsonPath("$.detail").value("Insufficient stock for product " + oilId))
            // Exact stock levels are business-sensitive and must not leak to clients.
            .andExpect(jsonPath("$.detail").value(not(containsString("available"))));

        // Product A (pasta) must be rolled back completely along with order/items/history/reservations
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

        // Cart preserved intact so customer can adjust quantities
        mockMvc.perform(get("/api/v1/carts/{cartId}", cartId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(2)));
    }

    @Test
    void placeOrder_uninitializedStock_returns409AndPreservesCart() throws Exception {
        long catId = createCategory("Bakery");
        long bagelId = createProduct(catId, "BAGEL-001", "Sesame Bagel", "1.80");

        String cartId = createCart(2L);
        addItem(cartId, bagelId, 1);

        mockMvc.perform(post("/api/v1/orders")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(cartId, UUID.randomUUID())))
            .andExpect(status().isConflict());

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class)).isZero();

        mockMvc.perform(get("/api/v1/carts/{cartId}", cartId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    void placeOrder_retryAfterRestock_succeedsWithSameCartAndIdempotencyKey() throws Exception {
        long catId = createCategory("Produce");
        long avocadoId = createProduct(catId, "AVO-001", "Avocado", "1.50");
        initializeStock(avocadoId, 2);

        String cartId = createCart(3L);
        addItem(cartId, avocadoId, 5);
        String idempotencyKey = UUID.randomUUID().toString();
        String payload = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cartId, idempotencyKey);

        // First attempt fails with 409 and rolls back completely (idempotencyKey NOT locked)
        mockMvc.perform(post("/api/v1/orders")
                .contentType(APPLICATION_JSON)
                .content(payload))
            .andExpect(status().isConflict());

        // Restock +5 -> total 7
        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", avocadoId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "IN", "quantityDelta": 5, "reference": "MANUAL:restock"}
                    """))
            .andExpect(status().isCreated());

        // Retry with same cart and idempotencyKey -> 201 Created CONFIRMED
        mockMvc.perform(post("/api/v1/orders")
                .contentType(APPLICATION_JSON)
                .content(payload))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andExpect(jsonPath("$.totalAmount").value(7.50));

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class)).isEqualTo(1);
        assertLedgerInvariant(avocadoId, 2);
    }
}
