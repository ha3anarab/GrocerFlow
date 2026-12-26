package com.hassan.GrocerFlow;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OrderingApiTests extends IntegrationTestSupport {

    @Test
    void cartLifecycle_createAddIncrementUpdateRemoveAndErrorCases() throws Exception {
        String admin = adminToken();
        AuthSession customer = registerCustomer("c1@grocerflow.local", "cust_one", DEFAULT_PASSWORD, "Customer One");

        long catId = createCategory("Dairy");
        long milkId = createProduct(catId, "MILK-001", "Whole Milk", "2.50");
        long butterId = createProduct(catId, "BUTTER-001", "Salted Butter", "4.00");

        String cartId = createCart(customer.token());
        jdbcTemplate.update(
            "UPDATE carts SET updated_at = now() - interval '10 seconds' WHERE id = ?::uuid",
            cartId
        );
        MvcResult initialCart = mockMvc.perform(get("/api/v1/carts/{cartId}", cartId)
                .with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andReturn();
        Instant initialUpdatedAt = Instant.parse(JsonPath.read(initialCart.getResponse().getContentAsString(), "$.updatedAt"));

        // Add milk qty 2 -> subtotal 5.00, updatedAt advances
        mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "quantity": 2}
                    """.formatted(milkId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.customerId").value(customer.userId()))
            .andExpect(jsonPath("$.items", hasSize(1)))
            .andExpect(jsonPath("$.items[0].quantity").value(2))
            .andExpect(jsonPath("$.items[0].unitPrice").value(2.50))
            .andExpect(jsonPath("$.items[0].lineTotal").value(5.00))
            .andExpect(jsonPath("$.subtotal").value(5.00))
            .andExpect(result -> {
                Instant afterAdd = Instant.parse(JsonPath.read(result.getResponse().getContentAsString(), "$.updatedAt"));
                assertThat(afterAdd).isAfter(initialUpdatedAt);
            });

        // Re-add milk qty 3 -> increments to 5, subtotal 12.50
        mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "quantity": 3}
                    """.formatted(milkId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(1)))
            .andExpect(jsonPath("$.items[0].quantity").value(5))
            .andExpect(jsonPath("$.subtotal").value(12.50));

        // Add butter qty 1 -> subtotal 16.50
        mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "quantity": 1}
                    """.formatted(butterId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(2)))
            .andExpect(jsonPath("$.subtotal").value(16.50));

        // Update milk qty to 1 -> subtotal 6.50
        mockMvc.perform(put("/api/v1/carts/{cartId}/items/{productId}", cartId, milkId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"quantity": 1}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.subtotal").value(6.50));

        // Remove butter -> subtotal 2.50
        mockMvc.perform(delete("/api/v1/carts/{cartId}/items/{productId}", cartId, butterId)
                .with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(1)))
            .andExpect(jsonPath("$.subtotal").value(2.50));

        // Deactivate butter -> add returns 409
        mockMvc.perform(patch("/api/v1/products/{id}/deactivate", butterId)
                .with(bearer(admin)))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "quantity": 1}
                    """.formatted(butterId)))
            .andExpect(status().isConflict());

        // Quantity > 99 -> 400 (DTO validation & cumulative increment cap)
        mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "quantity": 100}
                    """.formatted(milkId)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.quantity").exists());

        mockMvc.perform(put("/api/v1/carts/{cartId}/items/{productId}", cartId, milkId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"quantity": 60}
                    """))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "quantity": 50}
                    """.formatted(milkId)))
            .andExpect(status().isBadRequest());

        // Missing cart / product / item -> 404
        mockMvc.perform(get("/api/v1/carts/{cartId}", UUID.randomUUID())
                .with(bearer(customer.token())))
            .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": 999999, "quantity": 1}
                    """))
            .andExpect(status().isNotFound());

        mockMvc.perform(delete("/api/v1/carts/{cartId}/items/{productId}", cartId, butterId)
                .with(bearer(customer.token())))
            .andExpect(status().isNotFound());
    }

    @Test
    void placeOrder_happyPathPriceSnapshotTotalAndCartCleared() throws Exception {
        String admin = adminToken();
        AuthSession customer = registerCustomer("c2@grocerflow.local", "cust_two", DEFAULT_PASSWORD, "Customer Two");

        long catId = createCategory("Bakery");
        long breadId = createProduct(catId, "BREAD-001", "Sourdough", "3.00");
        long rollId = createProduct(catId, "ROLL-001", "Brioche Roll", "1.50");
        initializeStock(breadId, 10);
        initializeStock(rollId, 10);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, breadId, 2); // 6.00
        addItem(customer.token(), cartId, rollId, 4);  // 6.00 -> 12.00

        // Change bread price in catalog before placing order -> order must snapshot 4.25
        mockMvc.perform(put("/api/v1/products/{id}", breadId)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "categoryId": %d,
                      "name": "Sourdough",
                      "unitPrice": 4.25
                    }
                    """.formatted(catId)))
            .andExpect(status().isOk());

        String idempotencyKey = UUID.randomUUID().toString();
        MvcResult orderResult = mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "cartId": "%s",
                      "idempotencyKey": "%s"
                    }
                    """.formatted(cartId, idempotencyKey)))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.id").isNotEmpty())
            .andExpect(jsonPath("$.idempotencyKey").value(idempotencyKey))
            .andExpect(jsonPath("$.customerId").value(customer.userId()))
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andExpect(jsonPath("$.totalAmount").value(14.50))
            .andExpect(jsonPath("$.placedAt").isNotEmpty())
            .andExpect(jsonPath("$.updatedAt").isNotEmpty())
            .andExpect(jsonPath("$.version").value(greaterThanOrEqualTo(1)))
            .andExpect(jsonPath("$.items", hasSize(2)))
            .andExpect(jsonPath("$.statusHistory", hasSize(2)))
            .andExpect(jsonPath("$.statusHistory[0].status").value("PENDING"))
            .andExpect(jsonPath("$.statusHistory[0].reason").value("ORDER_CREATED"))
            .andExpect(jsonPath("$.statusHistory[0].actorId").value(customer.userId()))
            .andExpect(jsonPath("$.statusHistory[0].actorRole").value("CUSTOMER"))
            .andExpect(jsonPath("$.statusHistory[1].status").value("CONFIRMED"))
            .andExpect(jsonPath("$.statusHistory[1].reason").value("STOCK_RESERVED"))
            .andExpect(jsonPath("$.statusHistory[1].actorId").value(nullValue()))
            .andExpect(jsonPath("$.statusHistory[1].actorRole").value("SYSTEM"))
            .andReturn();

        String orderId = JsonPath.read(orderResult.getResponse().getContentAsString(), "$.id");

        // Change bread price again after order placed -> existing order snapshot must NOT change
        mockMvc.perform(put("/api/v1/products/{id}", breadId)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "categoryId": %d,
                      "name": "Sourdough",
                      "unitPrice": 9.99
                    }
                    """.formatted(catId)))
            .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/orders/{orderId}", orderId)
                .with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andExpect(jsonPath("$.totalAmount").value(14.50))
            .andExpect(jsonPath("$.items[0].unitPrice").value(4.25));

        mockMvc.perform(get("/api/v1/orders/{orderId}/history", orderId)
                .with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)))
            .andExpect(jsonPath("$[0].status").value("PENDING"))
            .andExpect(jsonPath("$[1].status").value("CONFIRMED"));

        mockMvc.perform(get("/api/v1/inventory/{productId}", breadId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(8))
            .andExpect(jsonPath("$.version").value(1));

        mockMvc.perform(get("/api/v1/inventory/{productId}", rollId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(6))
            .andExpect(jsonPath("$.version").value(1));

        mockMvc.perform(get("/api/v1/inventory/{productId}/movements", breadId)
                .with(bearer(admin)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)))
            .andExpect(jsonPath("$[0].type").value("OUT"))
            .andExpect(jsonPath("$[0].quantityDelta").value(-2))
            .andExpect(jsonPath("$[0].reference").value("ORDER:" + orderId));

        List<Map<String, Object>> reservations = jdbcTemplate.queryForList(
            "SELECT product_id, quantity, status, released_at FROM reservations WHERE order_id = ?::uuid ORDER BY product_id",
            orderId
        );
        assertThat(reservations).hasSize(2);
        assertThat(((Number) reservations.get(0).get("product_id")).longValue()).isEqualTo(breadId);
        assertThat(reservations.get(0).get("quantity")).isEqualTo(2);
        assertThat(reservations.get(0).get("status")).isEqualTo("ACTIVE");
        assertThat(reservations.get(0).get("released_at")).isNull();
        assertThat(((Number) reservations.get(1).get("product_id")).longValue()).isEqualTo(rollId);
        assertThat(reservations.get(1).get("quantity")).isEqualTo(4);
        assertThat(reservations.get(1).get("status")).isEqualTo("ACTIVE");

        assertLedgerInvariant(breadId, 8);
        assertLedgerInvariant(rollId, 6);

        mockMvc.perform(get("/api/v1/carts/{cartId}", cartId)
                .with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(0)))
            .andExpect(jsonPath("$.subtotal").value(0.00));
    }

    @Test
    void placeOrder_idempotencyKeyReturnsExistingOrderEvenAfterCartCleared() throws Exception {
        AuthSession customer = registerCustomer("c3@grocerflow.local", "cust_three", DEFAULT_PASSWORD, "Customer Three");
        long catId = createCategory("Produce");
        long appleId = createProduct(catId, "APPLE-001", "Honeycrisp", "2.25");
        initializeStock(appleId, 10);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, appleId, 3);

        String idempotencyKey = UUID.randomUUID().toString();
        String payload = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cartId, idempotencyKey);

        MvcResult first = mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content(payload))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andReturn();

        String firstOrderId = JsonPath.read(first.getResponse().getContentAsString(), "$.id");

        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content(payload))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(firstOrderId))
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andExpect(jsonPath("$.totalAmount").value(6.75));

        Integer orderCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class);
        assertThat(orderCount).isEqualTo(1);
        Integer reservationCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class);
        assertThat(reservationCount).isEqualTo(1);
        Integer outMovementCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE product_id = ? AND type = 'OUT'",
            Integer.class,
            appleId
        );
        assertThat(outMovementCount).isEqualTo(1);
        assertLedgerInvariant(appleId, 7);
    }

    @Test
    void placeOrder_deactivatedProductRejectedAndCartPreserved() throws Exception {
        String admin = adminToken();
        AuthSession customer = registerCustomer("c4@grocerflow.local", "cust_four", DEFAULT_PASSWORD, "Customer Four");
        long catId = createCategory("Beverages");
        long juiceId = createProduct(catId, "JUICE-001", "Apple Juice", "3.40");
        initializeStock(juiceId, 10);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, juiceId, 2);

        mockMvc.perform(patch("/api/v1/products/{id}/deactivate", juiceId)
                .with(bearer(admin)))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(cartId, UUID.randomUUID())))
            .andExpect(status().isConflict());

        mockMvc.perform(get("/api/v1/carts/{cartId}", cartId)
                .with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(1)))
            .andExpect(jsonPath("$.items[0].productId").value(juiceId));

        Integer orderCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class);
        assertThat(orderCount).isZero();
        Integer reservationCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class);
        assertThat(reservationCount).isZero();
        assertLedgerInvariant(juiceId, 10);
    }

    @Test
    void placeOrder_errorCasesAndValidation() throws Exception {
        AuthSession customer = registerCustomer("c5@grocerflow.local", "cust_five", DEFAULT_PASSWORD, "Customer Five");
        String emptyCartId = createCart(customer.token());

        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(emptyCartId, UUID.randomUUID())))
            .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(UUID.randomUUID(), UUID.randomUUID())))
            .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s"}
                    """.formatted(emptyCartId)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.idempotencyKey").exists());

        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "not-a-uuid"}
                    """.formatted(emptyCartId)))
            .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/orders/not-a-uuid")
                .with(bearer(customer.token())))
            .andExpect(status().isBadRequest());

        mockMvc.perform(get("/api/v1/orders/{orderId}", UUID.randomUUID())
                .with(bearer(customer.token())))
            .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/orders/{orderId}/history", UUID.randomUUID())
                .with(bearer(customer.token())))
            .andExpect(status().isNotFound());
    }

    @Test
    void listOrdersAndHistory_scopedForCustomersAndFilterableForAdmin() throws Exception {
        String admin = adminToken();
        AuthSession customer1 = registerCustomer("list1@grocerflow.local", "list_one", DEFAULT_PASSWORD, "List One");
        AuthSession customer2 = registerCustomer("list2@grocerflow.local", "list_two", DEFAULT_PASSWORD, "List Two");

        long catId = createCategory("Snacks");
        long chipsId = createProduct(catId, "CHIPS-001", "Sea Salt Chips", "2.00");
        initializeStock(chipsId, 10);

        String cart1 = createCart(customer1.token());
        addItem(customer1.token(), cart1, chipsId, 1);
        placeOrder(customer1.token(), cart1, UUID.randomUUID().toString());

        String cart2 = createCart(customer2.token());
        addItem(customer2.token(), cart2, chipsId, 2);
        placeOrder(customer2.token(), cart2, UUID.randomUUID().toString());

        // Customer 1 sees only their own order
        mockMvc.perform(get("/api/v1/orders").with(bearer(customer1.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1)))
            .andExpect(jsonPath("$[0].customerId").value(customer1.userId()));

        // Customer 1 cannot query customer 2's orders
        mockMvc.perform(get("/api/v1/orders")
                .with(bearer(customer1.token()))
                .param("customerId", String.valueOf(customer2.userId())))
            .andExpect(status().isForbidden());

        // Admin sees all orders and can filter by status + customerId
        mockMvc.perform(get("/api/v1/orders").with(bearer(admin)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)));

        mockMvc.perform(get("/api/v1/orders")
                .with(bearer(admin))
                .param("status", "CONFIRMED"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)));

        mockMvc.perform(get("/api/v1/orders")
                .with(bearer(admin))
                .param("customerId", String.valueOf(customer1.userId())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1)))
            .andExpect(jsonPath("$[0].customerId").value(customer1.userId()));

        mockMvc.perform(get("/api/v1/orders")
                .with(bearer(admin))
                .param("status", "PENDING")
                .param("customerId", String.valueOf(customer1.userId())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void placeOrder_concurrentSameIdempotencyKey_createsSingleOrder() throws Exception {
        AuthSession customer = registerCustomer("race1@grocerflow.local", "race_one", DEFAULT_PASSWORD, "Race One");
        long catId = createCategory("Bakery");
        long breadId = createProduct(catId, "BREAD-RACE", "Sourdough", "3.00");
        initializeStock(breadId, 2);
        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, breadId, 2);

        String idempotencyKey = UUID.randomUUID().toString();
        String payload = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cartId, idempotencyKey);

        List<MvcResult> results = runConcurrently(
            () -> mockMvc.perform(post("/api/v1/orders").with(bearer(customer.token())).contentType(APPLICATION_JSON).content(payload)).andReturn(),
            () -> mockMvc.perform(post("/api/v1/orders").with(bearer(customer.token())).contentType(APPLICATION_JSON).content(payload)).andReturn()
        );

        List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).sorted().toList();
        assertThat(statuses).containsExactly(200, 201);

        String orderId0 = JsonPath.read(results.get(0).getResponse().getContentAsString(), "$.id");
        String orderId1 = JsonPath.read(results.get(1).getResponse().getContentAsString(), "$.id");
        assertThat(orderId0).isEqualTo(orderId1);
        String orderStatus = JsonPath.read(results.get(0).getResponse().getContentAsString(), "$.status");
        assertThat(orderStatus).isEqualTo("CONFIRMED");

        Integer orderCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class);
        assertThat(orderCount).isEqualTo(1);
        Integer reservationCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class);
        assertThat(reservationCount).isEqualTo(1);
        assertLedgerInvariant(breadId, 0);
    }

    @Test
    void placeOrder_concurrentDifferentIdempotencyKeysOnSameCart_onlyOneSucceeds() throws Exception {
        AuthSession customer = registerCustomer("race2@grocerflow.local", "race_two", DEFAULT_PASSWORD, "Race Two");
        long catId = createCategory("Produce");
        long appleId = createProduct(catId, "APPLE-RACE", "Apple", "2.00");
        initializeStock(appleId, 5);
        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, appleId, 1);

        String payload1 = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cartId, UUID.randomUUID());
        String payload2 = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cartId, UUID.randomUUID());

        List<MvcResult> results = runConcurrently(
            () -> mockMvc.perform(post("/api/v1/orders").with(bearer(customer.token())).contentType(APPLICATION_JSON).content(payload1)).andReturn(),
            () -> mockMvc.perform(post("/api/v1/orders").with(bearer(customer.token())).contentType(APPLICATION_JSON).content(payload2)).andReturn()
        );

        List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).sorted().toList();
        assertThat(statuses).containsExactly(201, 400);

        Integer orderCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class);
        assertThat(orderCount).isEqualTo(1);
        Integer reservationCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class);
        assertThat(reservationCount).isEqualTo(1);
        assertLedgerInvariant(appleId, 4);
    }

    @Test
    void placeOrder_concurrentSameIdempotencyKeyDifferentCarts_recoversToSingleOrder() throws Exception {
        AuthSession customer = registerCustomer("race3@grocerflow.local", "race_three", DEFAULT_PASSWORD, "Race Three");
        long catId = createCategory("Dairy");
        long milkId = createProduct(catId, "MILK-RACE", "Milk", "2.50");
        initializeStock(milkId, 1);
        String cart1 = createCart(customer.token());
        addItem(customer.token(), cart1, milkId, 1);
        String cart2 = createCart(customer.token());
        addItem(customer.token(), cart2, milkId, 1);

        String sharedKey = UUID.randomUUID().toString();
        String payload1 = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cart1, sharedKey);
        String payload2 = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cart2, sharedKey);

        List<MvcResult> results = runConcurrently(
            () -> mockMvc.perform(post("/api/v1/orders").with(bearer(customer.token())).contentType(APPLICATION_JSON).content(payload1)).andReturn(),
            () -> mockMvc.perform(post("/api/v1/orders").with(bearer(customer.token())).contentType(APPLICATION_JSON).content(payload2)).andReturn()
        );

        List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).sorted().toList();
        assertThat(statuses).containsExactly(200, 201);

        String orderId0 = JsonPath.read(results.get(0).getResponse().getContentAsString(), "$.id");
        String orderId1 = JsonPath.read(results.get(1).getResponse().getContentAsString(), "$.id");
        assertThat(orderId0).isEqualTo(orderId1);
        String orderStatus = JsonPath.read(results.get(0).getResponse().getContentAsString(), "$.status");
        assertThat(orderStatus).isEqualTo("CONFIRMED");

        Integer orderCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class);
        assertThat(orderCount).isEqualTo(1);
        Integer reservationCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class);
        assertThat(reservationCount).isEqualTo(1);
        assertLedgerInvariant(milkId, 0);
    }

    @Test
    void addItem_concurrentIncrementsOnSameCart_noLostUpdates() throws Exception {
        AuthSession customer = registerCustomer("cart-race@grocerflow.local", "cart_race", DEFAULT_PASSWORD, "Cart Race");
        long catId = createCategory("Produce");
        long pearId = createProduct(catId, "PEAR-RACE", "Conference Pear", "1.25");
        String cartId = createCart(customer.token());

        String payload = """
            {"productId": %d, "quantity": 1}
            """.formatted(pearId);

        List<MvcResult> results = runConcurrently(List.of(
            () -> mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .with(bearer(customer.token())).contentType(APPLICATION_JSON).content(payload)).andReturn(),
            () -> mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .with(bearer(customer.token())).contentType(APPLICATION_JSON).content(payload)).andReturn(),
            () -> mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .with(bearer(customer.token())).contentType(APPLICATION_JSON).content(payload)).andReturn(),
            () -> mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .with(bearer(customer.token())).contentType(APPLICATION_JSON).content(payload)).andReturn()
        ));

        assertThat(results.stream().map(r -> r.getResponse().getStatus()).toList())
            .containsOnly(200);

        mockMvc.perform(get("/api/v1/carts/{cartId}", cartId)
                .with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(1)))
            .andExpect(jsonPath("$.items[0].quantity").value(4))
            .andExpect(jsonPath("$.subtotal").value(5.00));
    }

    @Test
    void placeOrder_totalAmountExceedingStoragePrecision_returns400AndPreservesCart() throws Exception {
        AuthSession customer = registerCustomer("overflow@grocerflow.local", "overflow_user", DEFAULT_PASSWORD, "Overflow User");
        long catId = createCategory("Luxury");
        long item1 = createProduct(catId, "LUX-1", "Luxury Item 1", "99999999.99");
        long item2 = createProduct(catId, "LUX-2", "Luxury Item 2", "99999999.99");
        initializeStock(item1, 100);
        initializeStock(item2, 100);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, item1, 99);
        addItem(customer.token(), cartId, item2, 99);

        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(cartId, UUID.randomUUID())))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.title").value("Bad Request"));

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class)).isZero();
        assertLedgerInvariant(item1, 100);
        assertLedgerInvariant(item2, 100);

        mockMvc.perform(get("/api/v1/carts/{cartId}", cartId)
                .with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(2)));
    }
}
