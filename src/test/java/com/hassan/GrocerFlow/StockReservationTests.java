package com.hassan.GrocerFlow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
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
class StockReservationTests {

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

    @Test
    void placeOrder_twoConcurrentOrdersForLastUnit_exactlyOneWinsNoOverselling() throws Exception {
        long catId = createCategory("Dairy");
        long cheeseId = createProduct(catId, "CHEESE-LAST", "Aged Gouda", "6.50");
        initializeStock(cheeseId, 1);

        String cart1 = createCart(10L);
        addItem(cart1, cheeseId, 1);
        String cart2 = createCart(20L);
        addItem(cart2, cheeseId, 1);

        String payload1 = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cart1, UUID.randomUUID());
        String payload2 = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cart2, UUID.randomUUID());

        List<MvcResult> results = runConcurrently(
            () -> mockMvc.perform(post("/api/v1/orders").contentType(APPLICATION_JSON).content(payload1)).andReturn(),
            () -> mockMvc.perform(post("/api/v1/orders").contentType(APPLICATION_JSON).content(payload2)).andReturn()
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

        String winningCartId = (results.get(0).getResponse().getStatus() == 201) ? cart1 : cart2;
        String losingCartId = winningCartId.equals(cart1) ? cart2 : cart1;

        mockMvc.perform(get("/api/v1/carts/{cartId}", winningCartId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(0)));
        mockMvc.perform(get("/api/v1/carts/{cartId}", losingCartId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.items", hasSize(1)));
    }

    /**
     * Smoke test: two overlapping multi-item orders (cart item order reversed) both succeed with the ledger intact.
     * NOTE: this does not deterministically prove deadlock freedom (the race window is tiny, and ordering also sorts
     * lines before calling inventory). A deterministic lock-ordering test is planned for D10.
     */
    @Test
    void placeOrder_concurrentOverlappingMultiItemOrders_bothSucceed() throws Exception {
        long catId = createCategory("Beverages");
        long productA = createProduct(catId, "DRINK-A", "Sparkling Water", "1.20");
        long productB = createProduct(catId, "DRINK-B", "Orange Soda", "1.50");
        initializeStock(productA, 2);
        initializeStock(productB, 2);

        String cart1 = createCart(100L);
        addItem(cart1, productB, 1);
        addItem(cart1, productA, 1);

        String cart2 = createCart(200L);
        addItem(cart2, productA, 1);
        addItem(cart2, productB, 1);

        String payload1 = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cart1, UUID.randomUUID());
        String payload2 = """
            {"cartId": "%s", "idempotencyKey": "%s"}
            """.formatted(cart2, UUID.randomUUID());

        List<MvcResult> results = runConcurrently(
            () -> mockMvc.perform(post("/api/v1/orders").contentType(APPLICATION_JSON).content(payload1)).andReturn(),
            () -> mockMvc.perform(post("/api/v1/orders").contentType(APPLICATION_JSON).content(payload2)).andReturn()
        );

        List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).sorted().toList();
        assertThat(statuses).containsExactly(201, 201);

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM reservations WHERE status = 'ACTIVE'", Integer.class)).isEqualTo(4);
        assertLedgerInvariant(productA, 0);
        assertLedgerInvariant(productB, 0);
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

    private void initializeStock(long productId, int initialQuantity) throws Exception {
        mockMvc.perform(post("/api/v1/inventory")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "initialQuantity": %d}
                    """.formatted(productId, initialQuantity)))
            .andExpect(status().isCreated());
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
}
