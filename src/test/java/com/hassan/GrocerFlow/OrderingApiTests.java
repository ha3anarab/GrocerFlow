package com.hassan.GrocerFlow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class OrderingApiTests {

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();
        cleanDatabase();
    }

    @AfterEach
    void cleanDatabase() {
        jdbcTemplate.execute(
            "TRUNCATE TABLE order_status_history, order_items, orders, cart_items, carts, reservations, stock_movements, stock, products, categories RESTART IDENTITY CASCADE"
        );
    }

    @Test
    void cartLifecycle_createAddIncrementUpdateRemoveAndErrorCases() throws Exception {
        long catId = createCategory("Dairy");
        long milkId = createProduct(catId, "MILK-001", "Whole Milk", "2.50");
        long butterId = createProduct(catId, "BUTTER-001", "Salted Butter", "4.00");

        String cartId = createCart(101L);
        MvcResult initialCart = mockMvc.perform(get("/api/v1/carts/{cartId}", cartId))
            .andExpect(status().isOk())
            .andReturn();
        Instant initialUpdatedAt = Instant.parse(JsonPath.read(initialCart.getResponse().getContentAsString(), "$.updatedAt"));
        Thread.sleep(20);

        // Add milk qty 2 -> subtotal 5.00, updatedAt advances
        mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "quantity": 2}
                    """.formatted(milkId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.customerId").value(101))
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
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "quantity": 1}
                    """.formatted(butterId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(2)))
            .andExpect(jsonPath("$.subtotal").value(16.50));

        // Update milk qty to 1 -> subtotal 6.50
        mockMvc.perform(put("/api/v1/carts/{cartId}/items/{productId}", cartId, milkId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"quantity": 1}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.subtotal").value(6.50));

        // Remove butter -> subtotal 2.50
        mockMvc.perform(delete("/api/v1/carts/{cartId}/items/{productId}", cartId, butterId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(1)))
            .andExpect(jsonPath("$.subtotal").value(2.50));

        // Deactivate butter -> add returns 409
        mockMvc.perform(patch("/api/v1/products/{id}/deactivate", butterId))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "quantity": 1}
                    """.formatted(butterId)))
            .andExpect(status().isConflict());

        // Quantity > 99 -> 400 (DTO validation & cumulative increment cap)
        mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "quantity": 100}
                    """.formatted(milkId)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.quantity").exists());

        mockMvc.perform(put("/api/v1/carts/{cartId}/items/{productId}", cartId, milkId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"quantity": 60}
                    """))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "quantity": 50}
                    """.formatted(milkId)))
            .andExpect(status().isBadRequest());

        // Missing cart / product / item -> 404
        mockMvc.perform(get("/api/v1/carts/{cartId}", UUID.randomUUID()))
            .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": 999999, "quantity": 1}
                    """))
            .andExpect(status().isNotFound());

        mockMvc.perform(delete("/api/v1/carts/{cartId}/items/{productId}", cartId, butterId))
            .andExpect(status().isNotFound());
    }

    @Test
    void placeOrder_happyPathPriceSnapshotTotalAndCartCleared() throws Exception {
        long catId = createCategory("Bakery");
        long breadId = createProduct(catId, "BREAD-001", "Sourdough", "3.00");
        long rollId = createProduct(catId, "ROLL-001", "Brioche Roll", "1.50");
        initializeStock(breadId, 10);
        initializeStock(rollId, 10);

        String cartId = createCart(55L);
        addItem(cartId, breadId, 2); // 6.00
        addItem(cartId, rollId, 4);  // 6.00 -> 12.00

        // Change bread price in catalog before placing order -> order must snapshot 4.25
        mockMvc.perform(put("/api/v1/products/{id}", breadId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "categoryId": %d,
                      "sku": "BREAD-001",
                      "name": "Sourdough",
                      "unitPrice": 4.25
                    }
                    """.formatted(catId)))
            .andExpect(status().isOk());

        String idempotencyKey = UUID.randomUUID().toString();
        MvcResult orderResult = mockMvc.perform(post("/api/v1/orders")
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
            .andExpect(jsonPath("$.customerId").value(55))
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andExpect(jsonPath("$.totalAmount").value(14.50))
            .andExpect(jsonPath("$.placedAt").isNotEmpty())
            .andExpect(jsonPath("$.items", hasSize(2)))
            .andExpect(jsonPath("$.statusHistory", hasSize(2)))
            .andExpect(jsonPath("$.statusHistory[0].status").value("PENDING"))
            .andExpect(jsonPath("$.statusHistory[0].reason").value("ORDER_CREATED"))
            .andExpect(jsonPath("$.statusHistory[1].status").value("CONFIRMED"))
            .andExpect(jsonPath("$.statusHistory[1].reason").value("STOCK_RESERVED"))
            .andReturn();

        String orderId = JsonPath.read(orderResult.getResponse().getContentAsString(), "$.id");

        // Change bread price again after order placed -> existing order snapshot must NOT change
        mockMvc.perform(put("/api/v1/products/{id}", breadId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "categoryId": %d,
                      "sku": "BREAD-001",
                      "name": "Sourdough",
                      "unitPrice": 9.99
                    }
                    """.formatted(catId)))
            .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/orders/{orderId}", orderId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andExpect(jsonPath("$.totalAmount").value(14.50))
            .andExpect(jsonPath("$.items[0].unitPrice").value(4.25));

        mockMvc.perform(get("/api/v1/orders/{orderId}/history", orderId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)))
            .andExpect(jsonPath("$[0].status").value("PENDING"))
            .andExpect(jsonPath("$[1].status").value("CONFIRMED"));

        // Stock decremented, version incremented, OUT movements and ACTIVE reservations written
        mockMvc.perform(get("/api/v1/inventory/{productId}", breadId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(8))
            .andExpect(jsonPath("$.version").value(1));

        mockMvc.perform(get("/api/v1/inventory/{productId}", rollId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(6))
            .andExpect(jsonPath("$.version").value(1));

        mockMvc.perform(get("/api/v1/inventory/{productId}/movements", breadId))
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

        // Cart should be cleared
        mockMvc.perform(get("/api/v1/carts/{cartId}", cartId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(0)))
            .andExpect(jsonPath("$.subtotal").value(0.00));
    }

    @Test
    void placeOrder_idempotencyKeyReturnsExistingOrderEvenAfterCartCleared() throws Exception {
        long catId = createCategory("Produce");
        long appleId = createProduct(catId, "APPLE-001", "Honeycrisp", "2.25");
        initializeStock(appleId, 10);

        String cartId = createCart(12L);
        addItem(cartId, appleId, 3);

        String idempotencyKey = UUID.randomUUID().toString();
        String payload = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cartId, idempotencyKey);

        MvcResult first = mockMvc.perform(post("/api/v1/orders")
                .contentType(APPLICATION_JSON)
                .content(payload))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andReturn();

        String firstOrderId = JsonPath.read(first.getResponse().getContentAsString(), "$.id");

        // Replay with same idempotencyKey (even though cart is now empty) -> 200 OK, same order, no double deduction
        mockMvc.perform(post("/api/v1/orders")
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
        long catId = createCategory("Beverages");
        long juiceId = createProduct(catId, "JUICE-001", "Apple Juice", "3.40");
        initializeStock(juiceId, 10);

        String cartId = createCart(77L);
        addItem(cartId, juiceId, 2);

        mockMvc.perform(patch("/api/v1/products/{id}/deactivate", juiceId))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/orders")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(cartId, UUID.randomUUID())))
            .andExpect(status().isConflict());

        // Cart preserved (F4), no order persisted, stock untouched, no reservations
        mockMvc.perform(get("/api/v1/carts/{cartId}", cartId))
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
        String emptyCartId = createCart(null);

        // Empty cart -> 400
        mockMvc.perform(post("/api/v1/orders")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(emptyCartId, UUID.randomUUID())))
            .andExpect(status().isBadRequest());

        // Missing cart -> 404
        mockMvc.perform(post("/api/v1/orders")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(UUID.randomUUID(), UUID.randomUUID())))
            .andExpect(status().isNotFound());

        // Missing idempotencyKey -> 400 with field error
        mockMvc.perform(post("/api/v1/orders")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s"}
                    """.formatted(emptyCartId)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.idempotencyKey").exists());

        // Non-UUID idempotencyKey -> 400
        mockMvc.perform(post("/api/v1/orders")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "not-a-uuid"}
                    """.formatted(emptyCartId)))
            .andExpect(status().isBadRequest());

        // Invalid UUID path parameter -> 400
        mockMvc.perform(get("/api/v1/orders/not-a-uuid"))
            .andExpect(status().isBadRequest());

        // Missing order -> 404
        mockMvc.perform(get("/api/v1/orders/{orderId}", UUID.randomUUID()))
            .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/orders/{orderId}/history", UUID.randomUUID()))
            .andExpect(status().isNotFound());
    }

    @Test
    void listOrdersAndHistory_filterByStatusAndCustomerId() throws Exception {
        long catId = createCategory("Snacks");
        long chipsId = createProduct(catId, "CHIPS-001", "Sea Salt Chips", "2.00");
        initializeStock(chipsId, 10);

        String cart1 = createCart(10L);
        addItem(cart1, chipsId, 1);
        placeOrder(cart1, UUID.randomUUID().toString());

        String cart2 = createCart(20L);
        addItem(cart2, chipsId, 2);
        placeOrder(cart2, UUID.randomUUID().toString());

        mockMvc.perform(get("/api/v1/orders"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)));

        mockMvc.perform(get("/api/v1/orders").param("status", "CONFIRMED"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)));

        mockMvc.perform(get("/api/v1/orders").param("customerId", "10"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1)))
            .andExpect(jsonPath("$[0].customerId").value(10));

        mockMvc.perform(get("/api/v1/orders")
                .param("status", "PENDING")
                .param("customerId", "10"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void placeOrder_concurrentSameIdempotencyKey_createsSingleOrder() throws Exception {
        long catId = createCategory("Bakery");
        long breadId = createProduct(catId, "BREAD-RACE", "Sourdough", "3.00");
        initializeStock(breadId, 2);
        String cartId = createCart(1L);
        addItem(cartId, breadId, 2);

        String idempotencyKey = UUID.randomUUID().toString();
        String payload = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cartId, idempotencyKey);

        List<MvcResult> results = runConcurrently(
            () -> mockMvc.perform(post("/api/v1/orders").contentType(APPLICATION_JSON).content(payload)).andReturn(),
            () -> mockMvc.perform(post("/api/v1/orders").contentType(APPLICATION_JSON).content(payload)).andReturn()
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
        long catId = createCategory("Produce");
        long appleId = createProduct(catId, "APPLE-RACE", "Apple", "2.00");
        initializeStock(appleId, 5);
        String cartId = createCart(2L);
        addItem(cartId, appleId, 1);

        String payload1 = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cartId, UUID.randomUUID());
        String payload2 = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cartId, UUID.randomUUID());

        List<MvcResult> results = runConcurrently(
            () -> mockMvc.perform(post("/api/v1/orders").contentType(APPLICATION_JSON).content(payload1)).andReturn(),
            () -> mockMvc.perform(post("/api/v1/orders").contentType(APPLICATION_JSON).content(payload2)).andReturn()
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
        long catId = createCategory("Dairy");
        long milkId = createProduct(catId, "MILK-RACE", "Milk", "2.50");
        initializeStock(milkId, 1);
        String cart1 = createCart(3L);
        addItem(cart1, milkId, 1);
        String cart2 = createCart(3L);
        addItem(cart2, milkId, 1);

        String sharedKey = UUID.randomUUID().toString();
        String payload1 = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cart1, sharedKey);
        String payload2 = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cart2, sharedKey);

        List<MvcResult> results = runConcurrently(
            () -> mockMvc.perform(post("/api/v1/orders").contentType(APPLICATION_JSON).content(payload1)).andReturn(),
            () -> mockMvc.perform(post("/api/v1/orders").contentType(APPLICATION_JSON).content(payload2)).andReturn()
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

    private List<MvcResult> runConcurrently(Callable<MvcResult> task1, Callable<MvcResult> task2) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Callable<MvcResult>> tasks = List.of(task1, task2);
            List<Future<MvcResult>> futures = new ArrayList<>();
            for (Callable<MvcResult> task : tasks) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for concurrent start");
                    }
                    return task.call();
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<MvcResult> results = new ArrayList<>();
            for (Future<MvcResult> future : futures) {
                results.add(future.get(15, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }

    private long createCategory(String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/categories")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"name": "%s"}
                    """.formatted(name)))
            .andExpect(status().isCreated())
            .andReturn();
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private long createProduct(long categoryId, String sku, String name, String unitPrice) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/products")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"categoryId": %d, "sku": "%s", "name": "%s", "unitPrice": %s}
                    """.formatted(categoryId, sku, name, unitPrice)))
            .andExpect(status().isCreated())
            .andReturn();
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.id")).longValue();
    }

    private String createCart(Long customerId) throws Exception {
        String body = (customerId == null) ? "{}" : "{\"customerId\": " + customerId + "}";
        MvcResult result = mockMvc.perform(post("/api/v1/carts")
                .contentType(APPLICATION_JSON)
                .content(body))
            .andExpect(status().isCreated())
            .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }

    private void addItem(String cartId, long productId, int quantity) throws Exception {
        mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "quantity": %d}
                    """.formatted(productId, quantity)))
            .andExpect(status().isOk());
    }

    private void initializeStock(long productId, int initialQuantity) throws Exception {
        mockMvc.perform(post("/api/v1/inventory")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "initialQuantity": %d}
                    """.formatted(productId, initialQuantity)))
            .andExpect(status().isCreated());
    }

    private void assertLedgerInvariant(long productId, int expectedQuantity) {
        Integer deltaSum = jdbcTemplate.queryForObject(
            "SELECT COALESCE(SUM(quantity_delta), 0) FROM stock_movements WHERE product_id = ?",
            Integer.class,
            productId
        );
        Integer quantityOnHand = jdbcTemplate.queryForObject(
            "SELECT quantity_on_hand FROM stock WHERE product_id = ?",
            Integer.class,
            productId
        );
        assertThat(quantityOnHand).isEqualTo(expectedQuantity);
        assertThat(deltaSum).isEqualTo(expectedQuantity);
    }

    private void placeOrder(String cartId, String idempotencyKey) throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(cartId, idempotencyKey)))
            .andExpect(status().isCreated());
    }
}
