package com.hassan.GrocerFlow;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
abstract class IntegrationTestSupport {

    protected record AuthSession(long userId, String email, String username, String token) {
    }

    protected static final String DEFAULT_PASSWORD = "Password123!";

    @Autowired
    protected WebApplicationContext webApplicationContext;

    @Autowired
    protected JdbcTemplate jdbcTemplate;

    @Autowired
    protected PasswordEncoder passwordEncoder;

    protected MockMvc mockMvc;

    private String cachedAdminToken;

    @BeforeEach
    void setUpIntegrationTest() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
            .apply(springSecurity())
            .build();
        cleanDatabase();
        this.cachedAdminToken = null;
    }

    @AfterEach
    void cleanDatabase() {
        jdbcTemplate.execute(
            "TRUNCATE TABLE order_status_history, order_items, orders, cart_items, carts, reservations, stock_movements, stock, products, categories, refresh_tokens, users RESTART IDENTITY CASCADE"
        );
        this.cachedAdminToken = null;
    }

    protected RequestPostProcessor bearer(String token) {
        return request -> {
            request.addHeader(HttpHeaders.AUTHORIZATION, "Bearer " + token);
            return request;
        };
    }

    protected AuthSession registerCustomer(String email, String username, String password, String fullName)
        throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"email": "%s", "username": "%s", "password": "%s", "fullName": "%s"}
                    """.formatted(email, username, password, fullName)))
            .andExpect(status().isCreated())
            .andReturn();
        return parseAuthSession(result);
    }

    protected AuthSession login(String identifier, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"identifier": "%s", "password": "%s"}
                    """.formatted(identifier, password)))
            .andExpect(status().isOk())
            .andReturn();
        return parseAuthSession(result);
    }

    protected AuthSession createAdminAndLogin(String email, String username, String password) throws Exception {
        String hash = passwordEncoder.encode(password);
        jdbcTemplate.update(
            "INSERT INTO users (email, username, password_hash, full_name, role) VALUES (?, ?, ?, ?, 'ADMIN')",
            email.toLowerCase(),
            username.toLowerCase(),
            hash,
            "Test Admin"
        );
        return login(email, password);
    }

    protected String adminToken() throws Exception {
        if (cachedAdminToken == null) {
            cachedAdminToken = createAdminAndLogin(
                "admin-test@grocerflow.local",
                "admin_test",
                DEFAULT_PASSWORD
            ).token();
        }
        return cachedAdminToken;
    }

    private AuthSession parseAuthSession(MvcResult result) throws Exception {
        String json = result.getResponse().getContentAsString();
        long userId = ((Number) JsonPath.read(json, "$.user.id")).longValue();
        String email = JsonPath.read(json, "$.user.email");
        String username = JsonPath.read(json, "$.user.username");
        String token = JsonPath.read(json, "$.accessToken");
        return new AuthSession(userId, email, username, token);
    }

    protected long createCategory(String name) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/categories")
                .with(bearer(adminToken()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"name": "%s"}
                    """.formatted(name)))
            .andExpect(status().isCreated())
            .andReturn();
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.id")).longValue();
    }

    protected long createProduct(long categoryId, String sku, String name, String unitPrice) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/products")
                .with(bearer(adminToken()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"categoryId": %d, "sku": "%s", "name": "%s", "unitPrice": %s}
                    """.formatted(categoryId, sku, name, unitPrice)))
            .andExpect(status().isCreated())
            .andReturn();
        return ((Number) JsonPath.read(result.getResponse().getContentAsString(), "$.id")).longValue();
    }

    protected void initializeStock(long productId, int initialQuantity) throws Exception {
        mockMvc.perform(post("/api/v1/inventory")
                .with(bearer(adminToken()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "initialQuantity": %d}
                    """.formatted(productId, initialQuantity)))
            .andExpect(status().isCreated());
    }

    protected String createCart(String token) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/carts")
                .with(bearer(token)))
            .andExpect(status().isCreated())
            .andReturn();
        return JsonPath.read(result.getResponse().getContentAsString(), "$.id");
    }

    protected void addItem(String token, String cartId, long productId, int quantity) throws Exception {
        mockMvc.perform(post("/api/v1/carts/{cartId}/items", cartId)
                .with(bearer(token))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "quantity": %d}
                    """.formatted(productId, quantity)))
            .andExpect(status().isOk());
    }

    protected MvcResult placeOrderRaw(String token, String cartId, String idempotencyKey) throws Exception {
        return mockMvc.perform(post("/api/v1/orders")
                .with(bearer(token))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(cartId, idempotencyKey)))
            .andReturn();
    }

    protected void placeOrder(String token, String cartId, String idempotencyKey) throws Exception {
        mockMvc.perform(post("/api/v1/orders")
                .with(bearer(token))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(cartId, idempotencyKey)))
            .andExpect(status().isCreated());
    }

    protected void assertLedgerInvariant(long productId, int expectedQuantity) {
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

    protected <T> List<T> runConcurrently(List<Callable<T>> tasks) throws Exception {
        if (tasks == null || tasks.isEmpty()) {
            throw new IllegalArgumentException("Tasks must not be empty");
        }
        ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>(tasks.size());
            for (Callable<T> task : tasks) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for concurrent start");
                    }
                    return task.call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<T> results = new ArrayList<>(tasks.size());
            for (Future<T> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }
    }

    protected <T> List<T> runConcurrently(Callable<T> task1, Callable<T> task2) throws Exception {
        return runConcurrently(List.of(task1, task2));
    }
}
