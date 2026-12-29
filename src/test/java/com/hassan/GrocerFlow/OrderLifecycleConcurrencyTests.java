package com.hassan.GrocerFlow;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OrderLifecycleConcurrencyTests extends IntegrationTestSupport {

    @Autowired
    private PlatformTransactionManager transactionManager;

    private record OrderSnapshot(String orderId, long version) {}

    private record OperationOutcome(String type, int status, String body, String etag) {}

    private record EditAttempt(String orderId, long initialVersion, int status, String etag) {}

    private record CheckoutAttempt(AuthSession shopper, String cartId, int status) {}

    private OrderSnapshot placeConfirmedOrder(String token, String cartId) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/orders")
                .with(bearer(token))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(cartId, UUID.randomUUID())))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andReturn();
        String json = result.getResponse().getContentAsString();
        String orderId = JsonPath.read(json, "$.id");
        long version = ((Number) JsonPath.read(json, "$.version")).longValue();
        return new OrderSnapshot(orderId, version);
    }

    private MvcResult cancelOrderRaw(String token, String orderId, String reason) throws Exception {
        return mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", orderId)
                .with(bearer(token))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"reason": "%s"}
                    """.formatted(reason)))
            .andReturn();
    }

    private MvcResult modifyOrderItemsRaw(
        String token,
        String orderId,
        long expectedVersion,
        String itemsJson,
        String reason
    ) throws Exception {
        return mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(token))
                .header(HttpHeaders.IF_MATCH, "\"" + expectedVersion + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": %s, "reason": "%s"}
                    """.formatted(itemsJson, reason)))
            .andReturn();
    }

    private MvcResult transitionOrderRaw(String adminToken, String orderId, String targetStatus, String reason)
        throws Exception {
        return mockMvc.perform(post("/api/v1/orders/{orderId}/transition", orderId)
                .with(bearer(adminToken))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "%s", "reason": "%s"}
                    """.formatted(targetStatus, reason)))
            .andReturn();
    }

    private Integer waitForBlockedPid(Integer blockerPid, Future<?> waitingFuture, long timeoutSeconds)
        throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            if (waitingFuture.isDone()) {
                waitingFuture.get();
                throw new AssertionError("Expected thread to block on PID " + blockerPid + ", but it completed early");
            }
            List<Integer> pids = jdbcTemplate.queryForList(
                "SELECT pid FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid))",
                Integer.class,
                blockerPid
            );
            if (!pids.isEmpty()) {
                return pids.get(0);
            }
            Thread.sleep(20);
        }
        throw new AssertionError("Timed out waiting for thread to block on PID " + blockerPid);
    }

    private static void awaitLatch(CountDownLatch latch, String description) {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out " + description);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private int orderItemQuantity(String orderId, long productId) {
        return jdbcTemplate.queryForObject(
            "SELECT quantity FROM order_items WHERE order_id = ?::uuid AND product_id = ?",
            Integer.class,
            orderId, productId
        );
    }

    private int reservationQuantity(String orderId, long productId) {
        return jdbcTemplate.queryForObject(
            "SELECT quantity FROM reservations WHERE order_id = ?::uuid AND product_id = ?",
            Integer.class,
            orderId, productId
        );
    }

    private long stockVersion(long productId) {
        return jdbcTemplate.queryForObject(
            "SELECT version FROM stock WHERE product_id = ?",
            Long.class,
            productId
        );
    }

    private int quantityOnHand(long productId) {
        return jdbcTemplate.queryForObject(
            "SELECT quantity_on_hand FROM stock WHERE product_id = ?",
            Integer.class,
            productId
        );
    }

    @Test
    void concurrentDoubleCancel_tenThreadsOnMultiItemOrder_exactlyOneWinsAndSingleReleasePerSku() throws Exception {
        String admin = adminToken();
        AuthSession customer = registerCustomer("dc1@grocerflow.local", "dc_one", DEFAULT_PASSWORD, "Double Cancel");

        long catId = createCategory("Dairy");
        long milkId = createProduct(catId, "DC-MILK", "Whole Milk", "2.50");
        long cheeseId = createProduct(catId, "DC-CHEESE", "Aged Gouda", "5.50");
        initializeStock(milkId, 10);
        initializeStock(cheeseId, 8);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, milkId, 3);
        addItem(customer.token(), cartId, cheeseId, 2);
        OrderSnapshot order = placeConfirmedOrder(customer.token(), cartId);

        List<Callable<MvcResult>> tasks = new ArrayList<>(10);
        for (int i = 0; i < 8; i++) {
            int attempt = i;
            tasks.add(() -> cancelOrderRaw(customer.token(), order.orderId(), "Customer cancel " + attempt));
        }
        for (int i = 0; i < 2; i++) {
            int attempt = i;
            tasks.add(() -> cancelOrderRaw(admin, order.orderId(), "Admin cancel " + attempt));
        }

        List<MvcResult> results = runConcurrently(tasks);
        List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).toList();
        assertThat(statuses.stream().filter(s -> s == 200).count()).isEqualTo(1);
        assertThat(statuses.stream().filter(s -> s == 409).count()).isEqualTo(9);

        assertThat(jdbcTemplate.queryForObject(
            "SELECT status FROM orders WHERE id = ?::uuid", String.class, order.orderId()
        )).isEqualTo("CANCELLED");
        assertThat(jdbcTemplate.queryForObject(
            "SELECT version FROM orders WHERE id = ?::uuid", Long.class, order.orderId()
        )).isEqualTo(order.version() + 1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM order_status_history WHERE order_id = ?::uuid", Integer.class, order.orderId()
        )).isEqualTo(3);

        List<Map<String, Object>> reservations = jdbcTemplate.queryForList(
            "SELECT product_id, status, released_at FROM reservations WHERE order_id = ?::uuid ORDER BY product_id",
            order.orderId()
        );
        assertThat(reservations).hasSize(2);
        for (Map<String, Object> row : reservations) {
            assertThat(row.get("status")).isEqualTo("RELEASED");
            assertThat(row.get("released_at")).isNotNull();
        }

        String cancelRef = "CANCEL:" + order.orderId();
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE product_id = ? AND type = 'RELEASE' AND quantity_delta = 3 AND reference = ?",
            Integer.class, milkId, cancelRef
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE product_id = ? AND type = 'RELEASE' AND quantity_delta = 2 AND reference = ?",
            Integer.class, cheeseId, cancelRef
        )).isEqualTo(1);

        assertThat(stockVersion(milkId)).isEqualTo(2);
        assertThat(stockVersion(cheeseId)).isEqualTo(2);
        assertLedgerInvariant(milkId, 10);
        assertLedgerInvariant(cheeseId, 8);
    }

    @Test
    void concurrentCancelVsModify_deterministicBothOrderings_noDoubleReleaseOrOrphanedReservations() throws Exception {
        AuthSession customer = registerCustomer("cvm-det@grocerflow.local", "cvm_det", DEFAULT_PASSWORD, "CVM Det");

        long catId = createCategory("Dairy");
        long milkId = createProduct(catId, "CVM-MILK", "Milk", "2.00");
        long cheeseId = createProduct(catId, "CVM-CHEESE", "Cheese", "5.00");
        long butterId = createProduct(catId, "CVM-BUTTER", "Butter", "4.00");
        assertThat(milkId).isLessThan(cheeseId);
        assertThat(cheeseId).isLessThan(butterId);

        initializeStock(milkId, 10);
        initializeStock(cheeseId, 10);
        initializeStock(butterId, 10);

        String modifyItemsJson = """
            [{"productId": %d, "quantity": 5}, {"productId": %d, "quantity": 1}, {"productId": %d, "quantity": 2}]
            """.formatted(milkId, cheeseId, butterId);

        TransactionTemplate tx = new TransactionTemplate(transactionManager);

        // Part A: cancel acquires orders FOR UPDATE first -> modify deterministically observes CANCELLED (409).
        String cart1 = createCart(customer.token());
        addItem(customer.token(), cart1, milkId, 3);
        addItem(customer.token(), cart1, cheeseId, 2);
        OrderSnapshot order1 = placeConfirmedOrder(customer.token(), cart1);

        CountDownLatch lockedA1 = new CountDownLatch(1);
        CountDownLatch releaseBlocker1 = new CountDownLatch(1);
        AtomicReference<Integer> blockerPid1 = new AtomicReference<>();
        ExecutorService execA = Executors.newFixedThreadPool(3);
        try {
            Future<?> blocker1 = execA.submit(() -> tx.executeWithoutResult(status -> {
                blockerPid1.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                jdbcTemplate.queryForObject(
                    "SELECT id FROM stock WHERE product_id = ? FOR UPDATE",
                    Long.class, milkId
                );
                lockedA1.countDown();
                awaitLatch(releaseBlocker1, "waiting to release stock lock in Part A");
            }));

            assertThat(lockedA1.await(5, TimeUnit.SECONDS)).isTrue();
            Future<MvcResult> cancelFuture = execA.submit(
                () -> cancelOrderRaw(customer.token(), order1.orderId(), "Cancel first")
            );
            Integer cancelPid = waitForBlockedPid(blockerPid1.get(), cancelFuture, 10);

            Future<MvcResult> modifyFuture = execA.submit(
                () -> modifyOrderItemsRaw(customer.token(), order1.orderId(), order1.version(), modifyItemsJson, "Modify second")
            );
            waitForBlockedPid(cancelPid, modifyFuture, 10);

            releaseBlocker1.countDown();
            blocker1.get(15, TimeUnit.SECONDS);
            MvcResult cancelRes = cancelFuture.get(15, TimeUnit.SECONDS);
            MvcResult modifyRes = modifyFuture.get(15, TimeUnit.SECONDS);

            assertThat(cancelRes.getResponse().getStatus()).isEqualTo(200);
            assertThat(modifyRes.getResponse().getStatus()).isEqualTo(409);
        } finally {
            releaseBlocker1.countDown();
            execA.shutdownNow();
            execA.awaitTermination(5, TimeUnit.SECONDS);
        }

        assertThat(jdbcTemplate.queryForObject(
            "SELECT status FROM orders WHERE id = ?::uuid", String.class, order1.orderId()
        )).isEqualTo("CANCELLED");
        assertThat(jdbcTemplate.queryForObject(
            "SELECT version FROM orders WHERE id = ?::uuid", Long.class, order1.orderId()
        )).isEqualTo(order1.version() + 1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM order_status_history WHERE order_id = ?::uuid", Integer.class, order1.orderId()
        )).isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE reference = ?", Integer.class, "ORDER_MOD:" + order1.orderId()
        )).isZero();
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE reference = ? AND type = 'RELEASE'",
            Integer.class, "CANCEL:" + order1.orderId()
        )).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM reservations WHERE order_id = ?::uuid AND status = 'RELEASED' AND released_at IS NOT NULL",
            Integer.class, order1.orderId()
        )).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM reservations WHERE order_id = ?::uuid AND product_id = ?",
            Integer.class, order1.orderId(), butterId
        )).isZero();
        assertLedgerInvariant(milkId, 10);
        assertLedgerInvariant(cheeseId, 10);
        assertLedgerInvariant(butterId, 10);

        // Part B: modify acquires orders FOR UPDATE first -> cancel unblocks and releases ALL modified reservations incl. newly added butterId.
        String cart2 = createCart(customer.token());
        addItem(customer.token(), cart2, milkId, 3);
        addItem(customer.token(), cart2, cheeseId, 2);
        OrderSnapshot order2 = placeConfirmedOrder(customer.token(), cart2);

        CountDownLatch lockedA2 = new CountDownLatch(1);
        CountDownLatch releaseBlocker2 = new CountDownLatch(1);
        AtomicReference<Integer> blockerPid2 = new AtomicReference<>();
        ExecutorService execB = Executors.newFixedThreadPool(3);
        try {
            Future<?> blocker2 = execB.submit(() -> tx.executeWithoutResult(status -> {
                blockerPid2.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                jdbcTemplate.queryForObject(
                    "SELECT id FROM stock WHERE product_id = ? FOR UPDATE",
                    Long.class, milkId
                );
                lockedA2.countDown();
                awaitLatch(releaseBlocker2, "waiting to release stock lock in Part B");
            }));

            assertThat(lockedA2.await(5, TimeUnit.SECONDS)).isTrue();
            Future<MvcResult> modifyFuture = execB.submit(
                () -> modifyOrderItemsRaw(customer.token(), order2.orderId(), order2.version(), modifyItemsJson, "Modify first")
            );
            Integer modifyPid = waitForBlockedPid(blockerPid2.get(), modifyFuture, 10);

            Future<MvcResult> cancelFuture = execB.submit(
                () -> cancelOrderRaw(customer.token(), order2.orderId(), "Cancel after edit")
            );
            waitForBlockedPid(modifyPid, cancelFuture, 10);

            releaseBlocker2.countDown();
            blocker2.get(15, TimeUnit.SECONDS);
            MvcResult modifyRes = modifyFuture.get(15, TimeUnit.SECONDS);
            MvcResult cancelRes = cancelFuture.get(15, TimeUnit.SECONDS);

            assertThat(modifyRes.getResponse().getStatus()).isEqualTo(200);
            assertThat(cancelRes.getResponse().getStatus()).isEqualTo(200);
        } finally {
            releaseBlocker2.countDown();
            execB.shutdownNow();
            execB.awaitTermination(5, TimeUnit.SECONDS);
        }

        assertThat(jdbcTemplate.queryForObject(
            "SELECT status FROM orders WHERE id = ?::uuid", String.class, order2.orderId()
        )).isEqualTo("CANCELLED");
        assertThat(jdbcTemplate.queryForObject(
            "SELECT version FROM orders WHERE id = ?::uuid", Long.class, order2.orderId()
        )).isEqualTo(order2.version() + 2);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM order_status_history WHERE order_id = ?::uuid", Integer.class, order2.orderId()
        )).isEqualTo(4);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE reference = ?", Integer.class, "ORDER_MOD:" + order2.orderId()
        )).isEqualTo(3);

        String cancelRef2 = "CANCEL:" + order2.orderId();
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE reference = ? AND type = 'RELEASE'",
            Integer.class, cancelRef2
        )).isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT quantity_delta FROM stock_movements WHERE reference = ? AND type = 'RELEASE' AND product_id = ?",
            Integer.class, cancelRef2, milkId
        )).isEqualTo(5);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT quantity_delta FROM stock_movements WHERE reference = ? AND type = 'RELEASE' AND product_id = ?",
            Integer.class, cancelRef2, cheeseId
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT quantity_delta FROM stock_movements WHERE reference = ? AND type = 'RELEASE' AND product_id = ?",
            Integer.class, cancelRef2, butterId
        )).isEqualTo(2);

        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM reservations WHERE order_id = ?::uuid AND status = 'RELEASED' AND released_at IS NOT NULL",
            Integer.class, order2.orderId()
        )).isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM reservations WHERE order_id = ?::uuid AND status = 'ACTIVE'",
            Integer.class, order2.orderId()
        )).isZero();
        assertLedgerInvariant(milkId, 10);
        assertLedgerInvariant(cheeseId, 10);
        assertLedgerInvariant(butterId, 10);
    }

    @Test
    void concurrentCancelVsModify_barrierRace_alwaysConsistentAndRestoresFullStock() throws Exception {
        AuthSession customer = registerCustomer("cvm-race@grocerflow.local", "cvm_race", DEFAULT_PASSWORD, "CVM Race");

        long catId = createCategory("Produce");
        long pA = createProduct(catId, "CVMR-A", "Apple", "1.50");
        long pB = createProduct(catId, "CVMR-B", "Banana", "1.20");
        long pC = createProduct(catId, "CVMR-C", "Citrus", "2.00");
        initializeStock(pA, 10);
        initializeStock(pB, 10);
        initializeStock(pC, 10);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, pA, 3);
        addItem(customer.token(), cartId, pB, 2);
        OrderSnapshot order = placeConfirmedOrder(customer.token(), cartId);

        String modifyItemsJson = """
            [{"productId": %d, "quantity": 5}, {"productId": %d, "quantity": 1}, {"productId": %d, "quantity": 2}]
            """.formatted(pA, pB, pC);

        List<OperationOutcome> outcomes = runConcurrently(
            () -> {
                MvcResult res = cancelOrderRaw(customer.token(), order.orderId(), "Barrier cancel");
                return new OperationOutcome("cancel", res.getResponse().getStatus(), res.getResponse().getContentAsString(), res.getResponse().getHeader(HttpHeaders.ETAG));
            },
            () -> {
                MvcResult res = modifyOrderItemsRaw(customer.token(), order.orderId(), order.version(), modifyItemsJson, "Barrier modify");
                return new OperationOutcome("modify", res.getResponse().getStatus(), res.getResponse().getContentAsString(), res.getResponse().getHeader(HttpHeaders.ETAG));
            }
        );

        OperationOutcome cancel = outcomes.stream().filter(o -> o.type().equals("cancel")).findFirst().orElseThrow();
        OperationOutcome modify = outcomes.stream().filter(o -> o.type().equals("modify")).findFirst().orElseThrow();

        assertThat(cancel.status()).isEqualTo(200);
        assertThat(modify.status()).isIn(200, 409);

        assertThat(jdbcTemplate.queryForObject(
            "SELECT status FROM orders WHERE id = ?::uuid", String.class, order.orderId()
        )).isEqualTo("CANCELLED");
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM reservations WHERE order_id = ?::uuid AND status = 'ACTIVE'",
            Integer.class, order.orderId()
        )).isZero();

        assertLedgerInvariant(pA, 10);
        assertLedgerInvariant(pB, 10);
        assertLedgerInvariant(pC, 10);

        if (modify.status() == 409) {
            assertThat(jdbcTemplate.queryForObject(
                "SELECT version FROM orders WHERE id = ?::uuid", Long.class, order.orderId()
            )).isEqualTo(order.version() + 1);
            assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM stock_movements WHERE reference = ?", Integer.class, "ORDER_MOD:" + order.orderId()
            )).isZero();
            assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM stock_movements WHERE reference = ? AND type = 'RELEASE'",
                Integer.class, "CANCEL:" + order.orderId()
            )).isEqualTo(2);
            assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reservations WHERE order_id = ?::uuid", Integer.class, order.orderId()
            )).isEqualTo(2);
        } else {
            assertThat(jdbcTemplate.queryForObject(
                "SELECT version FROM orders WHERE id = ?::uuid", Long.class, order.orderId()
            )).isEqualTo(order.version() + 2);
            assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM stock_movements WHERE reference = ?", Integer.class, "ORDER_MOD:" + order.orderId()
            )).isEqualTo(3);
            assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM stock_movements WHERE reference = ? AND type = 'RELEASE'",
                Integer.class, "CANCEL:" + order.orderId()
            )).isEqualTo(3);
            assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reservations WHERE order_id = ?::uuid AND status = 'RELEASED'",
                Integer.class, order.orderId()
            )).isEqualTo(3);
        }
    }

    @Test
    void concurrentDoubleModifyWithSameVersion_exactlyOneWinsAndPreventsLostUpdate() throws Exception {
        AuthSession customer = registerCustomer("dmod@grocerflow.local", "dmod_one", DEFAULT_PASSWORD, "Double Mod");

        long catId = createCategory("Pantry");
        long pA = createProduct(catId, "DMOD-A", "Pasta", "2.00");
        long pB = createProduct(catId, "DMOD-B", "Sauce", "3.00");
        initializeStock(pA, 10);
        initializeStock(pB, 10);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, pA, 2);
        addItem(customer.token(), cartId, pB, 2);
        OrderSnapshot order = placeConfirmedOrder(customer.token(), cartId);

        List<Callable<OperationOutcome>> tasks = new ArrayList<>(6);
        for (int i = 1; i <= 6; i++) {
            int targetQtyA = 2 + i;
            String itemsJson = """
                [{"productId": %d, "quantity": %d}, {"productId": %d, "quantity": 1}]
                """.formatted(pA, targetQtyA, pB);
            tasks.add(() -> {
                MvcResult res = modifyOrderItemsRaw(customer.token(), order.orderId(), order.version(), itemsJson, "Tab " + targetQtyA);
                return new OperationOutcome(
                    String.valueOf(targetQtyA),
                    res.getResponse().getStatus(),
                    res.getResponse().getContentAsString(),
                    res.getResponse().getHeader(HttpHeaders.ETAG)
                );
            });
        }

        List<OperationOutcome> outcomes = runConcurrently(tasks);
        List<OperationOutcome> winners = outcomes.stream().filter(o -> o.status() == 200).toList();
        List<OperationOutcome> conflicts = outcomes.stream().filter(o -> o.status() == 409).toList();

        assertThat(winners).hasSize(1);
        assertThat(conflicts).hasSize(5);

        OperationOutcome winner = winners.get(0);
        int winnerQtyA = Integer.parseInt(winner.type());
        assertThat(winner.etag()).isEqualTo("\"" + (order.version() + 1) + "\"");

        assertThat(jdbcTemplate.queryForObject(
            "SELECT version FROM orders WHERE id = ?::uuid", Long.class, order.orderId()
        )).isEqualTo(order.version() + 1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM order_status_history WHERE order_id = ?::uuid", Integer.class, order.orderId()
        )).isEqualTo(3);

        assertThat(orderItemQuantity(order.orderId(), pA)).isEqualTo(winnerQtyA);
        assertThat(orderItemQuantity(order.orderId(), pB)).isEqualTo(1);
        assertThat(reservationQuantity(order.orderId(), pA)).isEqualTo(winnerQtyA);
        assertThat(reservationQuantity(order.orderId(), pB)).isEqualTo(1);

        String modRef = "ORDER_MOD:" + order.orderId();
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE reference = ?", Integer.class, modRef
        )).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT quantity_delta FROM stock_movements WHERE reference = ? AND product_id = ? AND type = 'OUT'",
            Integer.class, modRef, pA
        )).isEqualTo(-(winnerQtyA - 2));
        assertThat(jdbcTemplate.queryForObject(
            "SELECT quantity_delta FROM stock_movements WHERE reference = ? AND product_id = ? AND type = 'RELEASE'",
            Integer.class, modRef, pB
        )).isEqualTo(1);

        assertLedgerInvariant(pA, 10 - winnerQtyA);
        assertLedgerInvariant(pB, 9);
    }

    @Test
    void concurrentModifyVsTransitionToPicking_serializedByOrderRowLock_cutoffRespected() throws Exception {
        String admin = adminToken();
        AuthSession customer = registerCustomer("mvt@grocerflow.local", "mvt_one", DEFAULT_PASSWORD, "MVT Race");

        long catId = createCategory("Bakery");
        long pA = createProduct(catId, "MVT-A", "Baguette", "2.50");
        initializeStock(pA, 10);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, pA, 2);
        OrderSnapshot order = placeConfirmedOrder(customer.token(), cartId);

        String modifyItemsJson = """
            [{"productId": %d, "quantity": 4}]
            """.formatted(pA);

        List<OperationOutcome> outcomes = runConcurrently(
            () -> {
                MvcResult res = modifyOrderItemsRaw(customer.token(), order.orderId(), order.version(), modifyItemsJson, "Last-second edit");
                return new OperationOutcome("modify", res.getResponse().getStatus(), res.getResponse().getContentAsString(), res.getResponse().getHeader(HttpHeaders.ETAG));
            },
            () -> {
                MvcResult res = transitionOrderRaw(admin, order.orderId(), "PICKING", "Start picking");
                return new OperationOutcome("transition", res.getResponse().getStatus(), res.getResponse().getContentAsString(), res.getResponse().getHeader(HttpHeaders.ETAG));
            }
        );

        OperationOutcome transition = outcomes.stream().filter(o -> o.type().equals("transition")).findFirst().orElseThrow();
        OperationOutcome modify = outcomes.stream().filter(o -> o.type().equals("modify")).findFirst().orElseThrow();

        assertThat(transition.status()).isEqualTo(200);
        assertThat(modify.status()).isIn(200, 409);

        assertThat(jdbcTemplate.queryForObject(
            "SELECT status FROM orders WHERE id = ?::uuid", String.class, order.orderId()
        )).isEqualTo("PICKING");

        if (modify.status() == 409) {
            assertThat(jdbcTemplate.queryForObject(
                "SELECT version FROM orders WHERE id = ?::uuid", Long.class, order.orderId()
            )).isEqualTo(order.version() + 1);
            assertThat(orderItemQuantity(order.orderId(), pA)).isEqualTo(2);
            assertThat(reservationQuantity(order.orderId(), pA)).isEqualTo(2);
            assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM stock_movements WHERE reference = ?", Integer.class, "ORDER_MOD:" + order.orderId()
            )).isZero();
            assertLedgerInvariant(pA, 8);
        } else {
            assertThat(jdbcTemplate.queryForObject(
                "SELECT version FROM orders WHERE id = ?::uuid", Long.class, order.orderId()
            )).isEqualTo(order.version() + 2);
            assertThat(orderItemQuantity(order.orderId(), pA)).isEqualTo(4);
            assertThat(reservationQuantity(order.orderId(), pA)).isEqualTo(4);
            assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM stock_movements WHERE reference = ?", Integer.class, "ORDER_MOD:" + order.orderId()
            )).isEqualTo(1);
            assertLedgerInvariant(pA, 6);
        }
    }

    @Test
    void concurrentModifyIncreaseVsCheckoutsOnScarceSku_noOversellingAndExactCapacityAllocated() throws Exception {
        long catId = createCategory("Dairy");
        long scarceId = createProduct(catId, "SCARCE-EV", "Rare Cheese", "12.00");
        long otherId = createProduct(catId, "OTHER-EV", "Crackers", "3.00");
        initializeStock(scarceId, 5);
        initializeStock(otherId, 10);

        AuthSession editor = registerCustomer("editor0@grocerflow.local", "editor_zero", DEFAULT_PASSWORD, "Editor Zero");
        String editorCart = createCart(editor.token());
        addItem(editor.token(), editorCart, scarceId, 2);
        addItem(editor.token(), editorCart, otherId, 3);
        OrderSnapshot order0 = placeConfirmedOrder(editor.token(), editorCart);

        record Shopper(AuthSession auth, String cartId) {}
        List<Shopper> shoppers = new ArrayList<>(6);
        List<Callable<OperationOutcome>> tasks = new ArrayList<>(7);

        String modifyItemsJson = """
            [{"productId": %d, "quantity": 5}, {"productId": %d, "quantity": 1}]
            """.formatted(scarceId, otherId);
        tasks.add(() -> {
            MvcResult res = modifyOrderItemsRaw(editor.token(), order0.orderId(), order0.version(), modifyItemsJson, "Increase scarce");
            return new OperationOutcome("edit", res.getResponse().getStatus(), res.getResponse().getContentAsString(), res.getResponse().getHeader(HttpHeaders.ETAG));
        });

        for (int i = 1; i <= 6; i++) {
            AuthSession shopper = registerCustomer(
                "ev-shopper" + i + "@grocerflow.local",
                "ev_shopper_" + i,
                DEFAULT_PASSWORD,
                "EV Shopper " + i
            );
            String cartId = createCart(shopper.token());
            addItem(shopper.token(), cartId, scarceId, 2);
            shoppers.add(new Shopper(shopper, cartId));
            String key = UUID.randomUUID().toString();
            int idx = i - 1;
            tasks.add(() -> {
                MvcResult res = placeOrderRaw(shopper.token(), cartId, key);
                return new OperationOutcome("checkout-" + idx, res.getResponse().getStatus(), res.getResponse().getContentAsString(), res.getResponse().getHeader(HttpHeaders.ETAG));
            });
        }

        List<OperationOutcome> outcomes = runConcurrently(tasks);
        OperationOutcome edit = outcomes.stream().filter(o -> o.type().equals("edit")).findFirst().orElseThrow();
        List<OperationOutcome> checkouts = outcomes.stream().filter(o -> o.type().startsWith("checkout-")).toList();

        long checkoutWins = checkouts.stream().filter(o -> o.status() == 201).count();
        long checkoutConflicts = checkouts.stream().filter(o -> o.status() == 409).count();

        if (edit.status() == 200) {
            assertThat(checkoutWins).isZero();
            assertThat(checkoutConflicts).isEqualTo(6);
            assertThat(jdbcTemplate.queryForObject(
                "SELECT version FROM orders WHERE id = ?::uuid", Long.class, order0.orderId()
            )).isEqualTo(order0.version() + 1);
            assertThat(orderItemQuantity(order0.orderId(), scarceId)).isEqualTo(5);
            assertThat(orderItemQuantity(order0.orderId(), otherId)).isEqualTo(1);
            assertLedgerInvariant(scarceId, 0);
            assertLedgerInvariant(otherId, 9);
            for (Shopper s : shoppers) {
                mockMvc.perform(get("/api/v1/carts/{cartId}", s.cartId()).with(bearer(s.auth().token())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items", hasSize(1)));
            }
        } else {
            assertThat(edit.status()).isEqualTo(409);
            assertThat(checkoutWins).isEqualTo(1);
            assertThat(checkoutConflicts).isEqualTo(5);
            assertThat(jdbcTemplate.queryForObject(
                "SELECT version FROM orders WHERE id = ?::uuid", Long.class, order0.orderId()
            )).isEqualTo(order0.version());
            assertThat(orderItemQuantity(order0.orderId(), scarceId)).isEqualTo(2);
            assertThat(orderItemQuantity(order0.orderId(), otherId)).isEqualTo(3);
            assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM stock_movements WHERE reference = ?", Integer.class, "ORDER_MOD:" + order0.orderId()
            )).isZero();
            assertLedgerInvariant(scarceId, 1);
            assertLedgerInvariant(otherId, 7);

            for (OperationOutcome co : checkouts) {
                int idx = Integer.parseInt(co.type().substring("checkout-".length()));
                Shopper s = shoppers.get(idx);
                int expectedCartSize = (co.status() == 201) ? 0 : 1;
                mockMvc.perform(get("/api/v1/carts/{cartId}", s.cartId()).with(bearer(s.auth().token())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items", hasSize(expectedCartSize)));
            }
        }

        Integer activeReservedScarce = jdbcTemplate.queryForObject(
            "SELECT COALESCE(SUM(quantity), 0) FROM reservations WHERE product_id = ? AND status = 'ACTIVE'",
            Integer.class, scarceId
        );
        assertThat(activeReservedScarce).isEqualTo(5 - quantityOnHand(scarceId));
    }

    @Test
    void highContention_mixedEditsAndCheckoutsForScarceSku_exactCapacityAllocated() throws Exception {
        long catId = createCategory("Bakery");
        long scarceId = createProduct(catId, "SCARCE-HC", "Holiday Panettone", "18.00");
        initializeStock(scarceId, 13);

        List<AuthSession> editors = new ArrayList<>(4);
        List<OrderSnapshot> editorOrders = new ArrayList<>(4);
        for (int i = 1; i <= 4; i++) {
            AuthSession editor = registerCustomer(
                "hc-ed" + i + "@grocerflow.local",
                "hc_ed_" + i,
                DEFAULT_PASSWORD,
                "HC Editor " + i
            );
            String cartId = createCart(editor.token());
            addItem(editor.token(), cartId, scarceId, 2);
            editors.add(editor);
            editorOrders.add(placeConfirmedOrder(editor.token(), cartId));
        }
        assertThat(quantityOnHand(scarceId)).isEqualTo(5);

        List<AuthSession> shoppers = new ArrayList<>(6);
        List<String> shopperCarts = new ArrayList<>(6);
        for (int i = 1; i <= 6; i++) {
            AuthSession shopper = registerCustomer(
                "hc-sh" + i + "@grocerflow.local",
                "hc_sh_" + i,
                DEFAULT_PASSWORD,
                "HC Shopper " + i
            );
            String cartId = createCart(shopper.token());
            addItem(shopper.token(), cartId, scarceId, 2);
            shoppers.add(shopper);
            shopperCarts.add(cartId);
        }

        List<Callable<Object>> tasks = new ArrayList<>(10);
        for (int i = 0; i < 4; i++) {
            AuthSession editor = editors.get(i);
            OrderSnapshot order = editorOrders.get(i);
            String itemsJson = """
                [{"productId": %d, "quantity": 4}]
                """.formatted(scarceId);
            tasks.add(() -> {
                MvcResult res = modifyOrderItemsRaw(editor.token(), order.orderId(), order.version(), itemsJson, "Bump to 4");
                return new EditAttempt(order.orderId(), order.version(), res.getResponse().getStatus(), res.getResponse().getHeader(HttpHeaders.ETAG));
            });
        }
        for (int i = 0; i < 6; i++) {
            AuthSession shopper = shoppers.get(i);
            String cartId = shopperCarts.get(i);
            String key = UUID.randomUUID().toString();
            tasks.add(() -> {
                MvcResult res = placeOrderRaw(shopper.token(), cartId, key);
                return new CheckoutAttempt(shopper, cartId, res.getResponse().getStatus());
            });
        }

        List<Object> results = runConcurrently(tasks);
        List<EditAttempt> edits = results.stream()
            .filter(EditAttempt.class::isInstance)
            .map(EditAttempt.class::cast)
            .toList();
        List<CheckoutAttempt> checkouts = results.stream()
            .filter(CheckoutAttempt.class::isInstance)
            .map(CheckoutAttempt.class::cast)
            .toList();

        assertThat(edits).extracting(EditAttempt::status).allMatch(s -> s == 200 || s == 409);
        assertThat(checkouts).extracting(CheckoutAttempt::status).allMatch(s -> s == 201 || s == 409);

        long editWinners = edits.stream().filter(e -> e.status() == 200).count();
        long checkoutWinners = checkouts.stream().filter(c -> c.status() == 201).count();
        long totalConflicts = edits.stream().filter(e -> e.status() == 409).count()
            + checkouts.stream().filter(c -> c.status() == 409).count();

        assertThat(editWinners + checkoutWinners).isEqualTo(2);
        assertThat(totalConflicts).isEqualTo(8);

        assertThat(quantityOnHand(scarceId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COALESCE(SUM(quantity), 0) FROM reservations WHERE product_id = ? AND status = 'ACTIVE'",
            Integer.class, scarceId
        )).isEqualTo(12);
        assertLedgerInvariant(scarceId, 1);

        for (EditAttempt e : edits) {
            if (e.status() == 200) {
                assertThat(orderItemQuantity(e.orderId(), scarceId)).isEqualTo(4);
                assertThat(jdbcTemplate.queryForObject(
                    "SELECT version FROM orders WHERE id = ?::uuid", Long.class, e.orderId()
                )).isEqualTo(e.initialVersion() + 1);
            } else {
                assertThat(orderItemQuantity(e.orderId(), scarceId)).isEqualTo(2);
                assertThat(jdbcTemplate.queryForObject(
                    "SELECT version FROM orders WHERE id = ?::uuid", Long.class, e.orderId()
                )).isEqualTo(e.initialVersion());
                assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM stock_movements WHERE reference = ?", Integer.class, "ORDER_MOD:" + e.orderId()
                )).isZero();
            }
        }

        for (CheckoutAttempt c : checkouts) {
            int expectedSize = (c.status() == 201) ? 0 : 1;
            mockMvc.perform(get("/api/v1/carts/{cartId}", c.cartId()).with(bearer(c.shopper().token())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(expectedSize)));
        }
    }

    @Test
    void concurrentMultiItemCheckoutsEditsAndCancels_noDeadlocksAndLedgerIntact() throws Exception {
        long catId = createCategory("Beverages");
        long pA = createProduct(catId, "XOP-A", "Water", "1.00");
        long pB = createProduct(catId, "XOP-B", "Juice", "2.00");
        long pC = createProduct(catId, "XOP-C", "Tea", "3.00");
        assertThat(pA).isLessThan(pB);
        assertThat(pB).isLessThan(pC);

        initializeStock(pA, 50);
        initializeStock(pB, 50);
        initializeStock(pC, 50);

        List<AuthSession> existingUsers = new ArrayList<>(6);
        List<OrderSnapshot> existingOrders = new ArrayList<>(6);
        for (int i = 1; i <= 6; i++) {
            AuthSession u = registerCustomer(
                "xop-u" + i + "@grocerflow.local",
                "xop_u_" + i,
                DEFAULT_PASSWORD,
                "XOP User " + i
            );
            String cartId = createCart(u.token());
            addItem(u.token(), cartId, pA, 2);
            addItem(u.token(), cartId, pB, 2);
            addItem(u.token(), cartId, pC, 2);
            existingUsers.add(u);
            existingOrders.add(placeConfirmedOrder(u.token(), cartId));
        }

        // Stock after 6 orders of (2, 2, 2) = (38, 38, 38).
        assertThat(quantityOnHand(pA)).isEqualTo(38);
        assertThat(quantityOnHand(pB)).isEqualTo(38);
        assertThat(quantityOnHand(pC)).isEqualTo(38);

        List<AuthSession> shoppers = new ArrayList<>(4);
        List<String> shopperCarts = new ArrayList<>(4);
        for (int i = 1; i <= 4; i++) {
            AuthSession s = registerCustomer(
                "xop-s" + i + "@grocerflow.local",
                "xop_s_" + i,
                DEFAULT_PASSWORD,
                "XOP Shopper " + i
            );
            String cartId = createCart(s.token());
            if (i % 2 == 1) {
                addItem(s.token(), cartId, pC, 1);
                addItem(s.token(), cartId, pB, 1);
                addItem(s.token(), cartId, pA, 1);
            } else {
                addItem(s.token(), cartId, pA, 1);
                addItem(s.token(), cartId, pC, 1);
                addItem(s.token(), cartId, pB, 1);
            }
            shoppers.add(s);
            shopperCarts.add(cartId);
        }

        List<Callable<OperationOutcome>> tasks = new ArrayList<>(10);
        // Orders 0..2: cancel -> releases (6, 6, 6)
        for (int i = 0; i < 3; i++) {
            AuthSession u = existingUsers.get(i);
            OrderSnapshot order = existingOrders.get(i);
            tasks.add(() -> {
                MvcResult res = cancelOrderRaw(u.token(), order.orderId(), "XOP cancel");
                return new OperationOutcome("cancel", res.getResponse().getStatus(), null, null);
            });
        }
        // Orders 3..5: unsorted edits -> net delta: A (+0), B (+2), C (+2)
        String[] unsortedEdits = {
            """
                [{"productId": %d, "quantity": 4}, {"productId": %d, "quantity": 1}, {"productId": %d, "quantity": 3}]
                """.formatted(pC, pA, pB),
            """
                [{"productId": %d, "quantity": 1}, {"productId": %d, "quantity": 1}, {"productId": %d, "quantity": 4}]
                """.formatted(pB, pC, pA),
            """
                [{"productId": %d, "quantity": 3}, {"productId": %d, "quantity": 4}, {"productId": %d, "quantity": 1}]
                """.formatted(pC, pB, pA)
        };
        for (int i = 0; i < 3; i++) {
            AuthSession u = existingUsers.get(3 + i);
            OrderSnapshot order = existingOrders.get(3 + i);
            String itemsJson = unsortedEdits[i];
            tasks.add(() -> {
                MvcResult res = modifyOrderItemsRaw(u.token(), order.orderId(), order.version(), itemsJson, "XOP edit");
                return new OperationOutcome("edit", res.getResponse().getStatus(), null, null);
            });
        }
        // Shoppers 0..3: checkouts -> consumes (4, 4, 4)
        for (int i = 0; i < 4; i++) {
            AuthSession s = shoppers.get(i);
            String cartId = shopperCarts.get(i);
            String key = UUID.randomUUID().toString();
            tasks.add(() -> {
                MvcResult res = placeOrderRaw(s.token(), cartId, key);
                return new OperationOutcome("checkout", res.getResponse().getStatus(), null, null);
            });
        }

        List<OperationOutcome> outcomes = runConcurrently(tasks);
        assertThat(outcomes.stream().filter(o -> o.type().equals("cancel")).map(OperationOutcome::status)).containsOnly(200);
        assertThat(outcomes.stream().filter(o -> o.type().equals("edit")).map(OperationOutcome::status)).containsOnly(200);
        assertThat(outcomes.stream().filter(o -> o.type().equals("checkout")).map(OperationOutcome::status)).containsOnly(201);

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders WHERE status = 'CONFIRMED'", Integer.class)).isEqualTo(7);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM orders WHERE status = 'CANCELLED'", Integer.class)).isEqualTo(3);

        // Final stock: A = 38 + 6 - 0 - 4 = 40; B = 38 + 6 - 2 - 4 = 38; C = 38 + 6 - 2 - 4 = 38
        assertLedgerInvariant(pA, 40);
        assertLedgerInvariant(pB, 38);
        assertLedgerInvariant(pC, 38);

        for (long productId : List.of(pA, pB, pC)) {
            Integer activeReserved = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(quantity), 0) FROM reservations WHERE product_id = ? AND status = 'ACTIVE'",
                Integer.class, productId
            );
            Integer confirmedOrdered = jdbcTemplate.queryForObject(
                """
                SELECT COALESCE(SUM(oi.quantity), 0)
                  FROM order_items oi
                  JOIN orders o ON o.id = oi.order_id
                 WHERE oi.product_id = ?
                   AND o.status = 'CONFIRMED'
                """,
                Integer.class, productId
            );
            assertThat(activeReserved).isEqualTo(confirmedOrdered);
        }
    }
}
