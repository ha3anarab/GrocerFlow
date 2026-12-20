package com.hassan.GrocerFlow;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StockConcurrencyTests extends IntegrationTestSupport {

    private record OperationOutcome(String type, int status) {}

    private record ShopperCart(String token, String cartId) {}

    private ShopperCart createShopperCart(int index, long productId, int quantity) throws Exception {
        AuthSession shopper = registerCustomer(
            "shopper" + index + "@grocerflow.local",
            "shopper_" + index,
            DEFAULT_PASSWORD,
            "Shopper " + index
        );
        String cartId = createCart(shopper.token());
        addItem(shopper.token(), cartId, productId, quantity);
        return new ShopperCart(shopper.token(), cartId);
    }

    @Test
    void twoConcurrentOrdersForLastUnit_exactlyOneWinsNoOverselling() throws Exception {
        long catId = createCategory("Dairy");
        long cheeseId = createProduct(catId, "CHEESE-LAST", "Aged Gouda", "6.50");
        initializeStock(cheeseId, 1);

        ShopperCart shopper1 = createShopperCart(1, cheeseId, 1);
        ShopperCart shopper2 = createShopperCart(2, cheeseId, 1);

        String key1 = UUID.randomUUID().toString();
        String key2 = UUID.randomUUID().toString();

        List<MvcResult> results = runConcurrently(
            () -> placeOrderRaw(shopper1.token(), shopper1.cartId(), key1),
            () -> placeOrderRaw(shopper2.token(), shopper2.cartId(), key2)
        );

        List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).sorted().toList();
        assertThat(statuses).containsExactly(201, 409);

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders WHERE status = 'CONFIRMED'", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations WHERE status = 'ACTIVE'", Integer.class)).isEqualTo(1);

        mockMvc.perform(get("/api/v1/inventory/{productId}", cheeseId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(0))
            .andExpect(jsonPath("$.version").value(1));

        assertLedgerInvariant(cheeseId, 0);

        ShopperCart winner = (results.get(0).getResponse().getStatus() == 201) ? shopper1 : shopper2;
        ShopperCart loser = (winner == shopper1) ? shopper2 : shopper1;

        mockMvc.perform(get("/api/v1/carts/{cartId}", winner.cartId()).with(bearer(winner.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(0)));
        mockMvc.perform(get("/api/v1/carts/{cartId}", loser.cartId()).with(bearer(loser.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    void highContention_tenConcurrentOrdersForLastUnit_exactlyOneWins() throws Exception {
        long catId = createCategory("Dairy");
        long cheeseId = createProduct(catId, "CHEESE-HOT", "Rare Vintage Gouda", "9.90");
        initializeStock(cheeseId, 1);

        int shoppers = 10;
        List<ShopperCart> carts = new ArrayList<>(shoppers);
        List<Callable<MvcResult>> tasks = new ArrayList<>(shoppers);
        for (int i = 1; i <= shoppers; i++) {
            ShopperCart sc = createShopperCart(i, cheeseId, 1);
            carts.add(sc);
            String key = UUID.randomUUID().toString();
            tasks.add(() -> placeOrderRaw(sc.token(), sc.cartId(), key));
        }

        List<MvcResult> results = runConcurrently(tasks);
        List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).toList();
        assertThat(statuses.stream().filter(s -> s == 201).count()).isEqualTo(1);
        assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(9);

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders WHERE status = 'CONFIRMED'", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations WHERE status = 'ACTIVE'", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM reservations WHERE status = 'ACTIVE'", Integer.class)).isEqualTo(1);

        mockMvc.perform(get("/api/v1/inventory/{productId}", cheeseId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(0))
            .andExpect(jsonPath("$.version").value(1));

        assertLedgerInvariant(cheeseId, 0);

        for (int i = 0; i < shoppers; i++) {
            int expectedSize = (results.get(i).getResponse().getStatus() == 201) ? 0 : 1;
            ShopperCart sc = carts.get(i);
            mockMvc.perform(get("/api/v1/carts/{cartId}", sc.cartId()).with(bearer(sc.token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(expectedSize)));
        }
    }

    @Test
    void highContention_twelveConcurrentOrdersForScarceStock_exactCapacityAllocated() throws Exception {
        long catId = createCategory("Bakery");
        long loafId = createProduct(catId, "LOAF-SCARCE", "Country Sourdough", "4.50");
        initializeStock(loafId, 5);

        int shoppers = 12;
        List<ShopperCart> carts = new ArrayList<>(shoppers);
        List<Callable<MvcResult>> tasks = new ArrayList<>(shoppers);
        for (int i = 1; i <= shoppers; i++) {
            ShopperCart sc = createShopperCart(i, loafId, 2);
            carts.add(sc);
            String key = UUID.randomUUID().toString();
            tasks.add(() -> placeOrderRaw(sc.token(), sc.cartId(), key));
        }

        List<MvcResult> results = runConcurrently(tasks);
        List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).toList();
        assertThat(statuses.stream().filter(s -> s == 201).count()).isEqualTo(2);
        assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(10);

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders WHERE status = 'CONFIRMED'", Integer.class)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations WHERE status = 'ACTIVE'", Integer.class)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM reservations WHERE status = 'ACTIVE'", Integer.class)).isEqualTo(4);

        mockMvc.perform(get("/api/v1/inventory/{productId}", loafId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(1))
            .andExpect(jsonPath("$.version").value(2));

        assertLedgerInvariant(loafId, 1);

        for (int i = 0; i < shoppers; i++) {
            int expectedSize = (results.get(i).getResponse().getStatus() == 201) ? 0 : 1;
            ShopperCart sc = carts.get(i);
            mockMvc.perform(get("/api/v1/carts/{cartId}", sc.cartId()).with(bearer(sc.token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(expectedSize)));
        }
    }

    @Test
    void highContention_sixteenConcurrentOrdersWithSufficientStock_allSucceedWithoutFalseConflicts() throws Exception {
        long catId = createCategory("Produce");
        long appleId = createProduct(catId, "APPLE-HOT", "Honeycrisp Bag", "3.20");
        initializeStock(appleId, 100);

        int shoppers = 16;
        List<Callable<MvcResult>> tasks = new ArrayList<>(shoppers);
        for (int i = 1; i <= shoppers; i++) {
            ShopperCart sc = createShopperCart(i, appleId, 2);
            String key = UUID.randomUUID().toString();
            tasks.add(() -> placeOrderRaw(sc.token(), sc.cartId(), key));
        }

        List<MvcResult> results = runConcurrently(tasks);
        assertThat(results).hasSize(16);
        assertThat(results.stream().map(r -> r.getResponse().getStatus()).toList())
            .containsOnly(201);

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders WHERE status = 'CONFIRMED'", Integer.class)).isEqualTo(16);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations WHERE status = 'ACTIVE'", Integer.class)).isEqualTo(16);
        assertThat(jdbcTemplate.queryForObject("SELECT COALESCE(SUM(quantity), 0) FROM reservations WHERE status = 'ACTIVE'", Integer.class)).isEqualTo(32);

        mockMvc.perform(get("/api/v1/inventory/{productId}", appleId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(68))
            .andExpect(jsonPath("$.version").value(16));

        assertLedgerInvariant(appleId, 68);
    }

    @Test
    void concurrentOverlappingMultiItemOrders_noDeadlocksAndLedgerIntact() throws Exception {
        long catId = createCategory("Beverages");
        long productA = createProduct(catId, "DRINK-A", "Sparkling Water", "1.20");
        long productB = createProduct(catId, "DRINK-B", "Orange Soda", "1.50");
        long productC = createProduct(catId, "DRINK-C", "Ginger Beer", "2.10");
        assertThat(productA).isLessThan(productB);
        assertThat(productB).isLessThan(productC);

        initializeStock(productA, 8);
        initializeStock(productB, 8);
        initializeStock(productC, 8);

        int shoppers = 8;
        List<Callable<MvcResult>> tasks = new ArrayList<>(shoppers);
        for (int i = 1; i <= shoppers; i++) {
            AuthSession shopper = registerCustomer(
                "multi" + i + "@grocerflow.local",
                "multi_" + i,
                DEFAULT_PASSWORD,
                "Multi " + i
            );
            String cartId = createCart(shopper.token());
            if (i % 2 == 1) {
                addItem(shopper.token(), cartId, productC, 1);
                addItem(shopper.token(), cartId, productB, 1);
                addItem(shopper.token(), cartId, productA, 1);
            } else {
                addItem(shopper.token(), cartId, productA, 1);
                addItem(shopper.token(), cartId, productC, 1);
                addItem(shopper.token(), cartId, productB, 1);
            }
            String key = UUID.randomUUID().toString();
            tasks.add(() -> placeOrderRaw(shopper.token(), cartId, key));
        }

        List<MvcResult> results = runConcurrently(tasks);
        assertThat(results.stream().map(r -> r.getResponse().getStatus()).toList())
            .containsOnly(201);

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders WHERE status = 'CONFIRMED'", Integer.class)).isEqualTo(8);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations WHERE status = 'ACTIVE'", Integer.class)).isEqualTo(24);
        assertLedgerInvariant(productA, 0);
        assertLedgerInvariant(productB, 0);
        assertLedgerInvariant(productC, 0);
    }

    @Test
    void concurrentCheckoutsAndManualRestocks_preserveLedgerInvariantWithNoLostUpdates() throws Exception {
        String admin = adminToken();
        long catId = createCategory("Pantry");
        long riceId = createProduct(catId, "RICE-001", "Basmati Rice", "5.00");
        initializeStock(riceId, 10);

        List<Callable<OperationOutcome>> tasks = new ArrayList<>(10);
        for (int i = 1; i <= 6; i++) {
            ShopperCart sc = createShopperCart(i, riceId, 1);
            String key = UUID.randomUUID().toString();
            tasks.add(() -> {
                MvcResult result = placeOrderRaw(sc.token(), sc.cartId(), key);
                return new OperationOutcome("checkout", result.getResponse().getStatus());
            });
        }
        for (int i = 1; i <= 4; i++) {
            String reference = "MANUAL:restock-" + i;
            tasks.add(() -> {
                MvcResult result = mockMvc.perform(post("/api/v1/inventory/{productId}/movements", riceId)
                        .with(bearer(admin))
                        .contentType(APPLICATION_JSON)
                        .content("""
                            {"type": "IN", "quantityDelta": 1, "reference": "%s"}
                            """.formatted(reference)))
                    .andReturn();
                return new OperationOutcome("restock", result.getResponse().getStatus());
            });
        }

        List<OperationOutcome> outcomes = runConcurrently(tasks);
        List<OperationOutcome> checkouts = outcomes.stream().filter(o -> o.type().equals("checkout")).toList();
        List<OperationOutcome> restocks = outcomes.stream().filter(o -> o.type().equals("restock")).toList();

        assertThat(checkouts).hasSize(6);
        assertThat(checkouts).extracting(OperationOutcome::status).containsOnly(201);

        assertThat(restocks).hasSize(4);
        assertThat(restocks).extracting(OperationOutcome::status).allMatch(s -> s == 201 || s == 409);

        long succeededRestocks = restocks.stream().filter(o -> o.status() == 201).count();
        int expectedQty = 10 - 6 + (int) succeededRestocks;
        long expectedVersion = 6 + succeededRestocks;

        mockMvc.perform(get("/api/v1/inventory/{productId}", riceId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(expectedQty))
            .andExpect(jsonPath("$.version").value(expectedVersion));

        assertLedgerInvariant(riceId, expectedQty);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(6);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class)).isEqualTo(6);
    }
}
