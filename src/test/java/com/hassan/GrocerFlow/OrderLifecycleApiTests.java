package com.hassan.GrocerFlow;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class OrderLifecycleApiTests extends IntegrationTestSupport {

    private MvcResult placeConfirmedOrder(String token, String cartId) throws Exception {
        return mockMvc.perform(post("/api/v1/orders")
                .with(bearer(token))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"cartId": "%s", "idempotencyKey": "%s"}
                    """.formatted(cartId, UUID.randomUUID())))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andReturn();
    }

    @Test
    void cancelOrder_customerCancelsConfirmedOrder_releasesStockPreservesLedgerAndAuditsActor() throws Exception {
        String admin = adminToken();
        AuthSession customer = registerCustomer("cancel1@grocerflow.local", "cancel_one", DEFAULT_PASSWORD, "Cancel One");

        long catId = createCategory("Dairy");
        long milkId = createProduct(catId, "MILK-C1", "Whole Milk", "2.50");
        long cheeseId = createProduct(catId, "CHEESE-C1", "Gouda Cheese", "5.00");
        initializeStock(milkId, 10);
        initializeStock(cheeseId, 6);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, milkId, 3);
        addItem(customer.token(), cartId, cheeseId, 2);

        String placedJson = placeConfirmedOrder(customer.token(), cartId).getResponse().getContentAsString();
        String orderId = JsonPath.read(placedJson, "$.id");
        long initialVersion = ((Number) JsonPath.read(placedJson, "$.version")).longValue();

        jdbcTemplate.update(
            "UPDATE orders SET updated_at = now() - interval '10 seconds' WHERE id = ?::uuid",
            orderId
        );
        MvcResult beforeCancel = mockMvc.perform(get("/api/v1/orders/{orderId}", orderId)
                .with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andReturn();
        Instant beforeUpdatedAt = Instant.parse(JsonPath.read(beforeCancel.getResponse().getContentAsString(), "$.updatedAt"));

        MvcResult cancelResult = mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", orderId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"reason": "  Changed my mind  "}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(orderId))
            .andExpect(jsonPath("$.status").value("CANCELLED"))
            .andExpect(jsonPath("$.version").value(initialVersion + 1))
            .andExpect(jsonPath("$.statusHistory", hasSize(3)))
            .andExpect(jsonPath("$.statusHistory[2].status").value("CANCELLED"))
            .andExpect(jsonPath("$.statusHistory[2].reason").value("Changed my mind"))
            .andExpect(jsonPath("$.statusHistory[2].actorId").value(customer.userId()))
            .andExpect(jsonPath("$.statusHistory[2].actorRole").value("CUSTOMER"))
            .andReturn();

        Instant afterUpdatedAt = Instant.parse(JsonPath.read(cancelResult.getResponse().getContentAsString(), "$.updatedAt"));
        assertThat(afterUpdatedAt).isAfter(beforeUpdatedAt);

        mockMvc.perform(get("/api/v1/inventory/{productId}", milkId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(10))
            .andExpect(jsonPath("$.version").value(2));

        mockMvc.perform(get("/api/v1/inventory/{productId}", cheeseId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(6))
            .andExpect(jsonPath("$.version").value(2));

        List<Map<String, Object>> reservations = jdbcTemplate.queryForList(
            "SELECT product_id, status, released_at FROM reservations WHERE order_id = ?::uuid ORDER BY product_id",
            orderId
        );
        assertThat(reservations).hasSize(2);
        for (Map<String, Object> row : reservations) {
            assertThat(row.get("status")).isEqualTo("RELEASED");
            assertThat(row.get("released_at")).isNotNull();
        }

        mockMvc.perform(get("/api/v1/inventory/{productId}/movements", milkId)
                .with(bearer(admin)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].type").value("RELEASE"))
            .andExpect(jsonPath("$[0].quantityDelta").value(3))
            .andExpect(jsonPath("$[0].reference").value("CANCEL:" + orderId));

        mockMvc.perform(get("/api/v1/inventory/{productId}/movements", cheeseId)
                .with(bearer(admin)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[0].type").value("RELEASE"))
            .andExpect(jsonPath("$[0].quantityDelta").value(2))
            .andExpect(jsonPath("$[0].reference").value("CANCEL:" + orderId));

        assertLedgerInvariant(milkId, 10);
        assertLedgerInvariant(cheeseId, 6);
    }

    @Test
    void cancelOrder_optionalBodyAndAdminCancel_defaultReasonAndRecordActor() throws Exception {
        AuthSession admin = createAdminAndLogin("admin-cancel@grocerflow.local", "admin_cancel", DEFAULT_PASSWORD);
        AuthSession customer = registerCustomer("cancel2@grocerflow.local", "cancel_two", DEFAULT_PASSWORD, "Cancel Two");

        long catId = createCategory("Bakery");
        long breadId = createProduct(catId, "BREAD-C2", "Sourdough", "3.50");
        initializeStock(breadId, 10);

        // Customer cancels with no request body -> default reason "CANCELLED"
        String cart1 = createCart(customer.token());
        addItem(customer.token(), cart1, breadId, 2);
        String order1Id = JsonPath.read(placeConfirmedOrder(customer.token(), cart1).getResponse().getContentAsString(), "$.id");

        mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", order1Id)
                .with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CANCELLED"))
            .andExpect(jsonPath("$.statusHistory", hasSize(3)))
            .andExpect(jsonPath("$.statusHistory[2].reason").value("CANCELLED"))
            .andExpect(jsonPath("$.statusHistory[2].actorId").value(customer.userId()))
            .andExpect(jsonPath("$.statusHistory[2].actorRole").value("CUSTOMER"));

        // Admin cancels another customer's order with blank reason -> default reason "CANCELLED" and ADMIN actor
        String cart2 = createCart(customer.token());
        addItem(customer.token(), cart2, breadId, 4);
        String order2Id = JsonPath.read(placeConfirmedOrder(customer.token(), cart2).getResponse().getContentAsString(), "$.id");

        mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", order2Id)
                .with(bearer(admin.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"reason": "   "}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CANCELLED"))
            .andExpect(jsonPath("$.statusHistory", hasSize(3)))
            .andExpect(jsonPath("$.statusHistory[2].reason").value("CANCELLED"))
            .andExpect(jsonPath("$.statusHistory[2].actorId").value(admin.userId()))
            .andExpect(jsonPath("$.statusHistory[2].actorRole").value("ADMIN"));

        assertLedgerInvariant(breadId, 10);
    }

    @Test
    void cancelOrder_alreadyCancelled_returns409WithoutDoubleRelease() throws Exception {
        AuthSession customer = registerCustomer("cancel3@grocerflow.local", "cancel_three", DEFAULT_PASSWORD, "Cancel Three");

        long catId = createCategory("Produce");
        long appleId = createProduct(catId, "APPLE-C3", "Elstar Apple", "1.90");
        initializeStock(appleId, 8);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, appleId, 3);
        String orderId = JsonPath.read(placeConfirmedOrder(customer.token(), cartId).getResponse().getContentAsString(), "$.id");

        mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", orderId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"reason": "First cancel"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("CANCELLED"));

        mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", orderId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"reason": "Second cancel"}
                    """))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.title").value("Conflict"));

        Integer releaseMovements = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE product_id = ? AND type = 'RELEASE'",
            Integer.class,
            appleId
        );
        assertThat(releaseMovements).isEqualTo(1);
        assertLedgerInvariant(appleId, 8);
    }

    @Test
    void transitionOrder_fullForwardLifecycleAndCutoffRejectsCancelWith409() throws Exception {
        AuthSession admin = createAdminAndLogin("admin-trans@grocerflow.local", "admin_trans", DEFAULT_PASSWORD);
        AuthSession customer = registerCustomer("trans1@grocerflow.local", "trans_one", DEFAULT_PASSWORD, "Trans One");

        long catId = createCategory("Pantry");
        long pastaId = createProduct(catId, "PASTA-T1", "Fusilli", "2.20");
        initializeStock(pastaId, 10);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, pastaId, 2);
        String placedJson = placeConfirmedOrder(customer.token(), cartId).getResponse().getContentAsString();
        String orderId = JsonPath.read(placedJson, "$.id");
        long confirmedVersion = ((Number) JsonPath.read(placedJson, "$.version")).longValue();

        // CONFIRMED -> PICKING
        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", orderId)
                .with(bearer(admin.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "PICKING", "reason": "Started warehouse picking"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PICKING"))
            .andExpect(jsonPath("$.version").value(confirmedVersion + 1))
            .andExpect(jsonPath("$.statusHistory", hasSize(3)))
            .andExpect(jsonPath("$.statusHistory[2].status").value("PICKING"))
            .andExpect(jsonPath("$.statusHistory[2].reason").value("Started warehouse picking"))
            .andExpect(jsonPath("$.statusHistory[2].actorId").value(admin.userId()))
            .andExpect(jsonPath("$.statusHistory[2].actorRole").value("ADMIN"));

        // Customer cancel in PICKING -> 409 (cutoff)
        mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", orderId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"reason": "Too late"}
                    """))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.detail").value(containsString("picking has started")));

        // Admin cancel in PICKING -> 409 (cutoff)
        mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", orderId)
                .with(bearer(admin.token())))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.detail").value(containsString("picking has started")));

        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE product_id = ? AND type = 'RELEASE'",
            Integer.class,
            pastaId
        )).isZero();
        assertThat(jdbcTemplate.queryForObject(
            "SELECT status FROM reservations WHERE order_id = ?::uuid AND product_id = ?",
            String.class,
            orderId, pastaId
        )).isEqualTo("ACTIVE");
        assertThat(jdbcTemplate.queryForObject(
            "SELECT version FROM orders WHERE id = ?::uuid",
            Long.class,
            orderId
        )).isEqualTo(confirmedVersion + 1);
        assertLedgerInvariant(pastaId, 8);

        // PICKING -> PACKED (null reason -> default)
        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", orderId)
                .with(bearer(admin.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "PACKED"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("PACKED"))
            .andExpect(jsonPath("$.version").value(confirmedVersion + 2))
            .andExpect(jsonPath("$.statusHistory[3].reason").value("STATUS_TRANSITION:PACKED"));

        // PACKED -> OUT_FOR_DELIVERY
        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", orderId)
                .with(bearer(admin.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "OUT_FOR_DELIVERY", "reason": "Loaded onto van"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("OUT_FOR_DELIVERY"))
            .andExpect(jsonPath("$.version").value(confirmedVersion + 3));

        // OUT_FOR_DELIVERY -> DELIVERED
        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", orderId)
                .with(bearer(admin.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "DELIVERED", "reason": "Delivered to customer"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("DELIVERED"))
            .andExpect(jsonPath("$.version").value(confirmedVersion + 4))
            .andExpect(jsonPath("$.statusHistory", hasSize(6)))
            .andExpect(jsonPath("$.statusHistory[5].actorId").value(admin.userId()))
            .andExpect(jsonPath("$.statusHistory[5].actorRole").value("ADMIN"));

        // Cancel in DELIVERED -> 409
        mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", orderId)
                .with(bearer(customer.token())))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.detail").value(containsString("picking has started")));
    }

    @Test
    void transitionOrder_illegalTransitionsRejectedWith409AndCannotBypassCancel() throws Exception {
        String admin = adminToken();
        AuthSession customer = registerCustomer("ill1@grocerflow.local", "ill_one", DEFAULT_PASSWORD, "Illegal One");

        long catId = createCategory("Snacks");
        long chipsId = createProduct(catId, "CHIPS-I1", "Paprika Chips", "2.10");
        initializeStock(chipsId, 10);

        String cart1 = createCart(customer.token());
        addItem(customer.token(), cart1, chipsId, 2);
        String order1Id = JsonPath.read(placeConfirmedOrder(customer.token(), cart1).getResponse().getContentAsString(), "$.id");

        // Skip: CONFIRMED -> PACKED
        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order1Id)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "PACKED"}
                    """))
            .andExpect(status().isConflict());

        // Cannot bypass /cancel via /transition -> stock & ACTIVE reservation stay untouched
        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order1Id)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "CANCELLED"}
                    """))
            .andExpect(status().isConflict());
        assertThat(jdbcTemplate.queryForObject(
            "SELECT status FROM reservations WHERE order_id = ?::uuid AND product_id = ?",
            String.class,
            order1Id, chipsId
        )).isEqualTo("ACTIVE");
        assertLedgerInvariant(chipsId, 8);

        // Self & backward from CONFIRMED
        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order1Id)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "CONFIRMED"}
                    """))
            .andExpect(status().isConflict());

        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order1Id)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "PENDING"}
                    """))
            .andExpect(status().isConflict());

        // Advance to PICKING -> backward to CONFIRMED rejected
        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order1Id)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "PICKING"}
                    """))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order1Id)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "CONFIRMED"}
                    """))
            .andExpect(status().isConflict());

        // Advance to DELIVERED -> backward to OUT_FOR_DELIVERY rejected
        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order1Id)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "PACKED"}
                    """))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order1Id)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "OUT_FOR_DELIVERY"}
                    """))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order1Id)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "DELIVERED"}
                    """))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order1Id)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "OUT_FOR_DELIVERY"}
                    """))
            .andExpect(status().isConflict());

        // Second order: CANCELLED -> PICKING rejected
        String cart2 = createCart(customer.token());
        addItem(customer.token(), cart2, chipsId, 1);
        String order2Id = JsonPath.read(placeConfirmedOrder(customer.token(), cart2).getResponse().getContentAsString(), "$.id");

        mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", order2Id)
                .with(bearer(customer.token())))
            .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order2Id)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "PICKING"}
                    """))
            .andExpect(status().isConflict());
    }

    @Test
    void cancelAndTransition_validationMalformedAndNotFoundErrors() throws Exception {
        String admin = adminToken();
        AuthSession customer = registerCustomer("val1@grocerflow.local", "val_one", DEFAULT_PASSWORD, "Val One");
        UUID missingId = UUID.randomUUID();
        String tooLongReason = "x".repeat(256);

        // Unknown UUID -> 404
        mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", missingId)
                .with(bearer(customer.token())))
            .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", missingId)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "PICKING"}
                    """))
            .andExpect(status().isNotFound());

        // Invalid UUID -> 400
        mockMvc.perform(post("/api/v1/orders/not-a-uuid/cancel")
                .with(bearer(customer.token())))
            .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/orders/not-a-uuid/transition")
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "PICKING"}
                    """))
            .andExpect(status().isBadRequest());

        // Cancel validation & malformed JSON
        mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", missingId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"reason": "%s"}
                    """.formatted(tooLongReason)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.reason").exists());

        mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", missingId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("{bad-json"))
            .andExpect(status().isBadRequest());

        // Transition validation & invalid enum
        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", missingId)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("{}"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.targetStatus").exists());

        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", missingId)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "SHIPPED"}
                    """))
            .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", missingId)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "PICKING", "reason": "%s"}
                    """.formatted(tooLongReason)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.reason").exists());
    }

    @Test
    void cancelOrder_failureAfterRelease_rollsBackReservationsStockAndMovements() throws Exception {
        AuthSession customer = registerCustomer("rb-cancel@grocerflow.local", "rb_cancel", DEFAULT_PASSWORD, "Rollback Cancel");

        long catId = createCategory("Pantry");
        long oliveOilId = createProduct(catId, "OIL-CRB", "Olive Oil", "9.50");
        initializeStock(oliveOilId, 10);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, oliveOilId, 3);
        String orderId = JsonPath.read(placeConfirmedOrder(customer.token(), cartId).getResponse().getContentAsString(), "$.id");

        jdbcTemplate.execute("""
            CREATE OR REPLACE FUNCTION fail_cancelled_history() RETURNS TRIGGER AS $$
            BEGIN
                IF NEW.status = 'CANCELLED' THEN
                    RAISE EXCEPTION 'Simulated post-release failure' USING ERRCODE = '23514';
                END IF;
                RETURN NEW;
            END;
            $$ LANGUAGE plpgsql;
            """);
        jdbcTemplate.execute("""
            CREATE TRIGGER trg_fail_cancelled_history
            BEFORE INSERT ON order_status_history
            FOR EACH ROW EXECUTE FUNCTION fail_cancelled_history();
            """);

        try {
            mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", orderId)
                    .with(bearer(customer.token()))
                    .contentType(APPLICATION_JSON)
                    .content("""
                        {"reason": "Should roll back"}
                        """))
                .andExpect(status().isConflict());
        } finally {
            jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_fail_cancelled_history ON order_status_history");
            jdbcTemplate.execute("DROP FUNCTION IF EXISTS fail_cancelled_history()");
        }

        assertThat(jdbcTemplate.queryForObject(
            "SELECT status FROM orders WHERE id = ?::uuid",
            String.class,
            orderId
        )).isEqualTo("CONFIRMED");

        Map<String, Object> reservation = jdbcTemplate.queryForMap(
            "SELECT status, released_at FROM reservations WHERE order_id = ?::uuid AND product_id = ?",
            orderId, oliveOilId
        );
        assertThat(reservation.get("status")).isEqualTo("ACTIVE");
        assertThat(reservation.get("released_at")).isNull();

        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE product_id = ? AND type = 'RELEASE'",
            Integer.class,
            oliveOilId
        )).isZero();

        mockMvc.perform(get("/api/v1/inventory/{productId}", oliveOilId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(7))
            .andExpect(jsonPath("$.version").value(1));

        assertLedgerInvariant(oliveOilId, 7);
    }

    @Test
    void cancelVsTransition_concurrentRace_serializedCleanlyByOrderRowLock() throws Exception {
        String admin = adminToken();
        AuthSession customer = registerCustomer("race-ct@grocerflow.local", "race_ct", DEFAULT_PASSWORD, "Race CT");

        long catId = createCategory("Beverages");
        long juiceId = createProduct(catId, "JUICE-RACE", "Orange Juice", "3.00");
        initializeStock(juiceId, 10);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, juiceId, 4);
        String orderId = JsonPath.read(placeConfirmedOrder(customer.token(), cartId).getResponse().getContentAsString(), "$.id");

        List<MvcResult> results = runConcurrently(
            () -> mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", orderId)
                    .with(bearer(customer.token()))
                    .contentType(APPLICATION_JSON)
                    .content("""
                        {"reason": "Customer cancel race"}
                        """))
                .andReturn(),
            () -> mockMvc.perform(post("/api/v1/orders/{orderId}/transition", orderId)
                    .with(bearer(admin))
                    .contentType(APPLICATION_JSON)
                    .content("""
                        {"targetStatus": "PICKING", "reason": "Admin picking race"}
                        """))
                .andReturn()
        );

        List<Integer> statuses = results.stream().map(r -> r.getResponse().getStatus()).sorted().toList();
        assertThat(statuses).containsExactly(200, 409);

        String finalOrderStatus = jdbcTemplate.queryForObject(
            "SELECT status FROM orders WHERE id = ?::uuid",
            String.class,
            orderId
        );
        Integer releaseCount = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE product_id = ? AND type = 'RELEASE'",
            Integer.class,
            juiceId
        );
        String reservationStatus = jdbcTemplate.queryForObject(
            "SELECT status FROM reservations WHERE order_id = ?::uuid AND product_id = ?",
            String.class,
            orderId, juiceId
        );

        if ("CANCELLED".equals(finalOrderStatus)) {
            assertThat(releaseCount).isEqualTo(1);
            assertThat(reservationStatus).isEqualTo("RELEASED");
            assertLedgerInvariant(juiceId, 10);
        } else {
            assertThat(finalOrderStatus).isEqualTo("PICKING");
            assertThat(releaseCount).isZero();
            assertThat(reservationStatus).isEqualTo("ACTIVE");
            assertLedgerInvariant(juiceId, 6);
        }
    }

    private void updateProductPrice(String admin, long productId, long categoryId, String name, String price) throws Exception {
        mockMvc.perform(put("/api/v1/products/{id}", productId)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"categoryId": %d, "name": "%s", "unitPrice": %s}
                    """.formatted(categoryId, name, price)))
            .andExpect(status().isOk());
    }

    private void deactivateProduct(String admin, long productId) throws Exception {
        mockMvc.perform(patch("/api/v1/products/{id}/deactivate", productId)
                .with(bearer(admin)))
            .andExpect(status().isOk());
    }

    @Test
    void modifyOrderItems_picnicPricingMixedDeltasIfMatchAndInvariantI2() throws Exception {
        String admin = adminToken();
        AuthSession customer = registerCustomer("mod1@grocerflow.local", "mod_one", DEFAULT_PASSWORD, "Mod One");

        long catId = createCategory("Groceries");
        long incId = createProduct(catId, "MOD-INC", "Milk", "2.00");
        long decId = createProduct(catId, "MOD-DEC", "Cheese", "5.00");
        long unchId = createProduct(catId, "MOD-UNCH", "Bread", "3.00");
        long remId = createProduct(catId, "MOD-REM", "Yogurt", "4.00");
        long newId = createProduct(catId, "MOD-NEW", "Butter", "6.00");

        initializeStock(incId, 10);
        initializeStock(decId, 10);
        initializeStock(unchId, 10);
        initializeStock(remId, 10);
        initializeStock(newId, 10);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, incId, 2);
        addItem(customer.token(), cartId, decId, 3);
        addItem(customer.token(), cartId, unchId, 1);
        addItem(customer.token(), cartId, remId, 2);

        String placedJson = placeConfirmedOrder(customer.token(), cartId).getResponse().getContentAsString();
        String orderId = JsonPath.read(placedJson, "$.id");
        long initialVersion = ((Number) JsonPath.read(placedJson, "$.version")).longValue();

        // GET emits ETag matching version
        MvcResult getBefore = mockMvc.perform(get("/api/v1/orders/{orderId}", orderId)
                .with(bearer(customer.token())))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.ETAG, "\"" + initialVersion + "\""))
            .andReturn();
        Instant beforeUpdatedAt = Instant.parse(JsonPath.read(getBefore.getResponse().getContentAsString(), "$.updatedAt"));

        // Raise prices across catalog and deactivate decreased + removed SKUs
        updateProductPrice(admin, incId, catId, "Milk", "2.50");
        updateProductPrice(admin, decId, catId, "Cheese", "9.00");
        deactivateProduct(admin, decId);
        updateProductPrice(admin, unchId, catId, "Bread", "7.00");
        updateProductPrice(admin, remId, catId, "Yogurt", "8.00");
        deactivateProduct(admin, remId);
        updateProductPrice(admin, newId, catId, "Butter", "6.50");

        // Partial patch: increase incId (2->4), decrease decId (3->1), remove remId (2->0), add newId (0->2); leave unchId untouched
        MvcResult modResult = mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + initialVersion + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "items": [
                        {"productId": %d, "quantity": 4},
                        {"productId": %d, "quantity": 1},
                        {"productId": %d, "quantity": 0},
                        {"productId": %d, "quantity": 2}
                      ],
                      "reason": "  Adjusted before cutoff  "
                    }
                    """.formatted(incId, decId, remId, newId)))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.ETAG, "\"" + (initialVersion + 1) + "\""))
            .andExpect(jsonPath("$.version").value(initialVersion + 1))
            .andExpect(jsonPath("$.status").value("CONFIRMED"))
            .andExpect(jsonPath("$.totalAmount").value(31.00))
            .andExpect(jsonPath("$.items", hasSize(4)))
            .andExpect(jsonPath("$.statusHistory", hasSize(3)))
            .andExpect(jsonPath("$.statusHistory[2].status").value("CONFIRMED"))
            .andExpect(jsonPath("$.statusHistory[2].reason").value("Adjusted before cutoff"))
            .andExpect(jsonPath("$.statusHistory[2].actorId").value(customer.userId()))
            .andExpect(jsonPath("$.statusHistory[2].actorRole").value("CUSTOMER"))
            .andReturn();

        String modJson = modResult.getResponse().getContentAsString();
        Instant afterUpdatedAt = Instant.parse(JsonPath.read(modJson, "$.updatedAt"));
        assertThat(afterUpdatedAt).isAfter(beforeUpdatedAt);

        List<Map<String, Object>> items = JsonPath.read(modJson, "$.items");
        Map<Long, Map<String, Object>> itemByProduct = new java.util.HashMap<>();
        for (Map<String, Object> item : items) {
            itemByProduct.put(((Number) item.get("productId")).longValue(), item);
        }
        assertThat(((Number) itemByProduct.get(incId).get("quantity")).intValue()).isEqualTo(4);
        assertThat(((Number) itemByProduct.get(incId).get("unitPrice")).doubleValue()).isEqualTo(2.50);
        assertThat(((Number) itemByProduct.get(decId).get("quantity")).intValue()).isEqualTo(1);
        assertThat(((Number) itemByProduct.get(decId).get("unitPrice")).doubleValue()).isEqualTo(5.00);
        assertThat(((Number) itemByProduct.get(unchId).get("quantity")).intValue()).isEqualTo(1);
        assertThat(((Number) itemByProduct.get(unchId).get("unitPrice")).doubleValue()).isEqualTo(3.00);
        assertThat(itemByProduct).doesNotContainKey(remId);
        assertThat(((Number) itemByProduct.get(newId).get("quantity")).intValue()).isEqualTo(2);
        assertThat(((Number) itemByProduct.get(newId).get("unitPrice")).doubleValue()).isEqualTo(6.50);

        // Verify reservations
        List<Map<String, Object>> reservations = jdbcTemplate.queryForList(
            "SELECT product_id, quantity, status, released_at FROM reservations WHERE order_id = ?::uuid ORDER BY product_id",
            orderId
        );
        assertThat(reservations).hasSize(5);
        for (Map<String, Object> row : reservations) {
            long pid = ((Number) row.get("product_id")).longValue();
            if (pid == remId) {
                assertThat(row.get("status")).isEqualTo("RELEASED");
                assertThat(row.get("released_at")).isNotNull();
            } else {
                assertThat(row.get("status")).isEqualTo("ACTIVE");
                assertThat(row.get("released_at")).isNull();
            }
        }

        // Verify ORDER_MOD movement references and Invariant I2 across every SKU
        String expectedRef = "ORDER_MOD:" + orderId;
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE product_id = ? AND type = 'OUT' AND quantity_delta = -2 AND reference = ?",
            Integer.class, incId, expectedRef
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE product_id = ? AND type = 'RELEASE' AND quantity_delta = 2 AND reference = ?",
            Integer.class, decId, expectedRef
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE product_id = ? AND type = 'RELEASE' AND quantity_delta = 2 AND reference = ?",
            Integer.class, remId, expectedRef
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE product_id = ? AND type = 'OUT' AND quantity_delta = -2 AND reference = ?",
            Integer.class, newId, expectedRef
        )).isEqualTo(1);

        assertLedgerInvariant(incId, 6);
        assertLedgerInvariant(decId, 9);
        assertLedgerInvariant(unchId, 9);
        assertLedgerInvariant(remId, 10);
        assertLedgerInvariant(newId, 8);
    }

    @Test
    void modifyOrderItems_removeThenReaddAdminActorSameTotalVersionBumpAndNoOp() throws Exception {
        AuthSession admin = createAdminAndLogin("admin-mod@grocerflow.local", "admin_mod", DEFAULT_PASSWORD);
        AuthSession customer = registerCustomer("mod2@grocerflow.local", "mod_two", DEFAULT_PASSWORD, "Mod Two");

        long catId = createCategory("Pantry");
        long p1 = createProduct(catId, "MOD-SWAP1", "Pasta", "2.00");
        long p2 = createProduct(catId, "MOD-SWAP2", "Sauce", "3.00");
        initializeStock(p1, 20);
        initializeStock(p2, 20);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, p1, 3);
        addItem(customer.token(), cartId, p2, 2);

        String placedJson = placeConfirmedOrder(customer.token(), cartId).getResponse().getContentAsString();
        String orderId = JsonPath.read(placedJson, "$.id");
        long v1 = ((Number) JsonPath.read(placedJson, "$.version")).longValue();

        // 1. Remove p2 (total 12.00 -> 6.00)
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"expectedVersion": %d, "items": [{"productId": %d, "quantity": 0}]}
                    """.formatted(v1, p2)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.version").value(v1 + 1))
            .andExpect(jsonPath("$.totalAmount").value(6.00))
            .andExpect(jsonPath("$.items", hasSize(1)));

        assertThat(jdbcTemplate.queryForObject(
            "SELECT status FROM reservations WHERE order_id = ?::uuid AND product_id = ?",
            String.class, orderId, p2
        )).isEqualTo("RELEASED");

        // 2. Admin re-adds p2 at new live price 4.00 (reactivates RELEASED reservation row)
        updateProductPrice(admin.token(), p2, catId, "Sauce", "4.00");
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(admin.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"expectedVersion": %d, "items": [{"productId": %d, "quantity": 2}], "reason": "Re-added by admin"}
                    """.formatted(v1 + 1, p2)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.version").value(v1 + 2))
            .andExpect(jsonPath("$.totalAmount").value(14.00))
            .andExpect(jsonPath("$.items", hasSize(2)))
            .andExpect(jsonPath("$.statusHistory[3].actorId").value(admin.userId()))
            .andExpect(jsonPath("$.statusHistory[3].actorRole").value("ADMIN"));

        Map<String, Object> reactivated = jdbcTemplate.queryForMap(
            "SELECT quantity, status, released_at FROM reservations WHERE order_id = ?::uuid AND product_id = ?",
            orderId, p2
        );
        assertThat(reactivated.get("quantity")).isEqualTo(2);
        assertThat(reactivated.get("status")).isEqualTo("ACTIVE");
        assertThat(reactivated.get("released_at")).isNull();

        // 3. Same-total swap: p1 (3*2=6 -> 1*2=2) and p2 (2*4=8 -> 3*4=12) => total stays 14.00, version MUST bump +1
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + (v1 + 2) + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 1}, {"productId": %d, "quantity": 3}]}
                    """.formatted(p1, p2)))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.ETAG, "\"" + (v1 + 3) + "\""))
            .andExpect(jsonPath("$.version").value(v1 + 3))
            .andExpect(jsonPath("$.totalAmount").value(14.00))
            .andExpect(jsonPath("$.statusHistory", hasSize(5)));

        // 4. Complete no-op edit -> 200 OK, version unchanged, no extra history row
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + (v1 + 3) + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 1}, {"productId": %d, "quantity": 3}]}
                    """.formatted(p1, p2)))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.ETAG, "\"" + (v1 + 3) + "\""))
            .andExpect(jsonPath("$.version").value(v1 + 3))
            .andExpect(jsonPath("$.statusHistory", hasSize(5)));

        assertLedgerInvariant(p1, 19);
        assertLedgerInvariant(p2, 17);
    }

    @Test
    void modifyOrderItems_optimisticVersionGuards_ifMatchAndExpectedVersion() throws Exception {
        AuthSession customer = registerCustomer("mod3@grocerflow.local", "mod_three", DEFAULT_PASSWORD, "Mod Three");

        long catId = createCategory("Bakery");
        long breadId = createProduct(catId, "MOD-VER", "Bagel", "1.50");
        initializeStock(breadId, 10);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, breadId, 2);
        String placedJson = placeConfirmedOrder(customer.token(), cartId).getResponse().getContentAsString();
        String orderId = JsonPath.read(placedJson, "$.id");
        long v1 = ((Number) JsonPath.read(placedJson, "$.version")).longValue();

        // Missing both expectedVersion and If-Match -> 400
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 3}]}
                    """.formatted(breadId)))
            .andExpect(status().isBadRequest());

        // Conflicting If-Match and expectedVersion -> 400
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"expectedVersion": %d, "items": [{"productId": %d, "quantity": 3}]}
                    """.formatted(v1 + 1, breadId)))
            .andExpect(status().isBadRequest());

        // Malformed If-Match values -> 400
        for (String badIfMatch : List.of("", "W/\"1\"", "*", "\"abc\"", "\"-1\"", "\"1\", \"2\"", "\" 1 \"")) {
            mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                    .with(bearer(customer.token()))
                    .header(HttpHeaders.IF_MATCH, badIfMatch)
                    .contentType(APPLICATION_JSON)
                    .content("""
                        {"items": [{"productId": %d, "quantity": 3}]}
                        """.formatted(breadId)))
                .andExpect(status().isBadRequest());
        }

        // Stale expectedVersion -> 409
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"expectedVersion": %d, "items": [{"productId": %d, "quantity": 3}]}
                    """.formatted(v1 + 5, breadId)))
            .andExpect(status().isConflict());

        // Stale If-Match -> 409
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + (v1 + 5) + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 3}]}
                    """.formatted(breadId)))
            .andExpect(status().isConflict());

        // Matching If-Match and expectedVersion -> 200
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"expectedVersion": %d, "items": [{"productId": %d, "quantity": 3}]}
                    """.formatted(v1, breadId)))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.ETAG, "\"" + (v1 + 1) + "\""))
            .andExpect(jsonPath("$.version").value(v1 + 1));

        assertLedgerInvariant(breadId, 7);
    }

    @Test
    void modifyOrderItems_cutoffAndNonConfirmedStatuses_rejectedWith409() throws Exception {
        String admin = adminToken();
        AuthSession customer = registerCustomer("mod4@grocerflow.local", "mod_four", DEFAULT_PASSWORD, "Mod Four");

        long catId = createCategory("Beverages");
        long drinkId = createProduct(catId, "MOD-CUT", "Cola", "1.80");
        initializeStock(drinkId, 20);

        String cart1 = createCart(customer.token());
        addItem(customer.token(), cart1, drinkId, 2);
        String order1Id = JsonPath.read(placeConfirmedOrder(customer.token(), cart1).getResponse().getContentAsString(), "$.id");

        MvcResult pickingRes = mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order1Id)
                .with(bearer(admin))
                .contentType(APPLICATION_JSON)
                .content("""
                    {"targetStatus": "PICKING"}
                    """))
            .andExpect(status().isOk())
            .andReturn();
        long pickingVersion = ((Number) JsonPath.read(pickingRes.getResponse().getContentAsString(), "$.version")).longValue();

        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", order1Id)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + pickingVersion + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 4}]}
                    """.formatted(drinkId)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.detail").value(containsString("picking has started")));

        // Advance to DELIVERED -> still 409
        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order1Id)
                .with(bearer(admin)).contentType(APPLICATION_JSON).content("{\"targetStatus\":\"PACKED\"}"))
            .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order1Id)
                .with(bearer(admin)).contentType(APPLICATION_JSON).content("{\"targetStatus\":\"OUT_FOR_DELIVERY\"}"))
            .andExpect(status().isOk());
        MvcResult deliveredRes = mockMvc.perform(post("/api/v1/orders/{orderId}/transition", order1Id)
                .with(bearer(admin)).contentType(APPLICATION_JSON).content("{\"targetStatus\":\"DELIVERED\"}"))
            .andExpect(status().isOk()).andReturn();
        long deliveredVersion = ((Number) JsonPath.read(deliveredRes.getResponse().getContentAsString(), "$.version")).longValue();

        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", order1Id)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + deliveredVersion + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 4}]}
                    """.formatted(drinkId)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.detail").value(containsString("picking has started")));

        // CANCELLED order -> 409
        String cart2 = createCart(customer.token());
        addItem(customer.token(), cart2, drinkId, 1);
        String order2Id = JsonPath.read(placeConfirmedOrder(customer.token(), cart2).getResponse().getContentAsString(), "$.id");
        MvcResult cancelRes = mockMvc.perform(post("/api/v1/orders/{orderId}/cancel", order2Id)
                .with(bearer(customer.token())))
            .andExpect(status().isOk()).andReturn();
        long cancelledVersion = ((Number) JsonPath.read(cancelRes.getResponse().getContentAsString(), "$.version")).longValue();

        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", order2Id)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + cancelledVersion + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 3}]}
                    """.formatted(drinkId)))
            .andExpect(status().isConflict());

        assertLedgerInvariant(drinkId, 18);
    }

    @Test
    void modifyOrderItems_emptyResultF16ValidationAndCatalogErrors() throws Exception {
        String admin = adminToken();
        AuthSession customer = registerCustomer("mod5@grocerflow.local", "mod_five", DEFAULT_PASSWORD, "Mod Five");

        long catId = createCategory("Produce");
        long appleId = createProduct(catId, "MOD-VAL1", "Apple", "1.50");
        long inactiveId = createProduct(catId, "MOD-VAL2", "Seasonal Berry", "4.00");
        long priceyId = createProduct(catId, "MOD-VAL3", "Gold Saffron", "99999999.99");
        long priceyId2 = createProduct(catId, "MOD-VAL4", "Platinum Truffle", "99999999.99");
        initializeStock(appleId, 10);
        initializeStock(inactiveId, 10);
        initializeStock(priceyId, 200);
        initializeStock(priceyId2, 200);
        deactivateProduct(admin, inactiveId);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, appleId, 2);
        String placedJson = placeConfirmedOrder(customer.token(), cartId).getResponse().getContentAsString();
        String orderId = JsonPath.read(placedJson, "$.id");
        long v1 = ((Number) JsonPath.read(placedJson, "$.version")).longValue();

        // F16: reducing every item to 0 -> 400 instructing caller to use /cancel
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 0}]}
                    """.formatted(appleId)))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.detail").value(containsString("/cancel")));

        // Empty items, null element, duplicate productId, invalid qty/productId/reason
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                .contentType(APPLICATION_JSON)
                .content("{\"items\": []}"))
            .andExpect(status().isBadRequest());

        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                .contentType(APPLICATION_JSON)
                .content("{\"items\": [null]}"))
            .andExpect(status().isBadRequest());

        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 1}, {"productId": %d, "quantity": 2}]}
                    """.formatted(appleId, appleId)))
            .andExpect(status().isBadRequest());

        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": -1}]}
                    """.formatted(appleId)))
            .andExpect(status().isBadRequest());

        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 100}]}
                    """.formatted(appleId)))
            .andExpect(status().isBadRequest());

        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": 0, "quantity": 1}]}
                    """))
            .andExpect(status().isBadRequest());

        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 3}], "reason": "%s"}
                    """.formatted(appleId, "x".repeat(256))))
            .andExpect(status().isBadRequest());

        // Unknown order UUID -> 404; invalid UUID -> 400
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", UUID.randomUUID())
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"1\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 1}]}
                    """.formatted(appleId)))
            .andExpect(status().isNotFound());

        mockMvc.perform(patch("/api/v1/orders/not-a-uuid/items")
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"1\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 1}]}
                    """.formatted(appleId)))
            .andExpect(status().isBadRequest());

        // Unknown product on delta > 0 -> 404
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": 999999, "quantity": 1}]}
                    """))
            .andExpect(status().isNotFound());

        // Inactive product on delta > 0 -> 409
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 1}]}
                    """.formatted(inactiveId)))
            .andExpect(status().isConflict());

        // MAX_TOTAL_AMOUNT overflow -> 400 without mutating stock
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"items": [{"productId": %d, "quantity": 99}, {"productId": %d, "quantity": 99}]}
                    """.formatted(priceyId, priceyId2)))
            .andExpect(status().isBadRequest());

        // Order and stock remain untouched
        assertLedgerInvariant(appleId, 8);
        assertLedgerInvariant(priceyId, 200);
        assertLedgerInvariant(priceyId2, 200);
    }

    @Test
    void modifyOrderItems_shortageAndPostAdjustmentFailure_rollBackEntireTransaction() throws Exception {
        AuthSession customer = registerCustomer("mod6@grocerflow.local", "mod_six", DEFAULT_PASSWORD, "Mod Six");

        long catId = createCategory("Pantry");
        long p1 = createProduct(catId, "MOD-RB1", "Flour", "2.00");
        long p2 = createProduct(catId, "MOD-RB2", "Sugar", "3.00");
        initializeStock(p1, 10);
        initializeStock(p2, 5);

        String cartId = createCart(customer.token());
        addItem(customer.token(), cartId, p1, 3);
        addItem(customer.token(), cartId, p2, 2);
        String placedJson = placeConfirmedOrder(customer.token(), cartId).getResponse().getContentAsString();
        String orderId = JsonPath.read(placedJson, "$.id");
        long v1 = ((Number) JsonPath.read(placedJson, "$.version")).longValue();

        // 1. p1 decreases (would succeed), p2 asks +10 when only 3 remain -> 409 without leaking exact stock count
        mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                .with(bearer(customer.token()))
                .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "items": [
                        {"productId": %d, "quantity": 1},
                        {"productId": %d, "quantity": 12}
                      ]
                    }
                    """.formatted(p1, p2)))
            .andExpect(status().isConflict())
            .andExpect(jsonPath("$.detail").value(not(containsString("available"))))
            .andExpect(jsonPath("$.detail").value(not(containsString("3"))));

        assertThat(jdbcTemplate.queryForObject("SELECT version FROM orders WHERE id = ?::uuid", Long.class, orderId))
            .isEqualTo(v1);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM order_status_history WHERE order_id = ?::uuid", Integer.class, orderId))
            .isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM stock_movements WHERE reference = ?", Integer.class, "ORDER_MOD:" + orderId))
            .isZero();
        assertLedgerInvariant(p1, 7);
        assertLedgerInvariant(p2, 3);

        // 2. Post-adjustment trigger failure rolls back stock, reservations, movements, order_items, and orders
        jdbcTemplate.execute("""
            CREATE OR REPLACE FUNCTION fail_mod_history() RETURNS TRIGGER AS $$
            BEGIN
                IF NEW.reason = 'TRIGGER_ROLLBACK' THEN
                    RAISE EXCEPTION 'Simulated post-adjustment failure' USING ERRCODE = '23514';
                END IF;
                RETURN NEW;
            END;
            $$ LANGUAGE plpgsql;
            """);
        jdbcTemplate.execute("""
            CREATE TRIGGER trg_fail_mod_history
            BEFORE INSERT ON order_status_history
            FOR EACH ROW EXECUTE FUNCTION fail_mod_history();
            """);

        try {
            mockMvc.perform(patch("/api/v1/orders/{orderId}/items", orderId)
                    .with(bearer(customer.token()))
                    .header(HttpHeaders.IF_MATCH, "\"" + v1 + "\"")
                    .contentType(APPLICATION_JSON)
                    .content("""
                        {
                          "items": [
                            {"productId": %d, "quantity": 1},
                            {"productId": %d, "quantity": 4}
                          ],
                          "reason": "TRIGGER_ROLLBACK"
                        }
                        """.formatted(p1, p2)))
                .andExpect(status().isConflict());
        } finally {
            jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_fail_mod_history ON order_status_history");
            jdbcTemplate.execute("DROP FUNCTION IF EXISTS fail_mod_history()");
        }

        assertThat(jdbcTemplate.queryForObject("SELECT version FROM orders WHERE id = ?::uuid", Long.class, orderId))
            .isEqualTo(v1);
        assertThat(jdbcTemplate.queryForObject("SELECT quantity FROM order_items WHERE order_id = ?::uuid AND product_id = ?", Integer.class, orderId, p1))
            .isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject("SELECT quantity FROM order_items WHERE order_id = ?::uuid AND product_id = ?", Integer.class, orderId, p2))
            .isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT quantity FROM reservations WHERE order_id = ?::uuid AND product_id = ?", Integer.class, orderId, p1))
            .isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject("SELECT quantity FROM reservations WHERE order_id = ?::uuid AND product_id = ?", Integer.class, orderId, p2))
            .isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM stock_movements WHERE reference = ?", Integer.class, "ORDER_MOD:" + orderId))
            .isZero();
        assertLedgerInvariant(p1, 7);
        assertLedgerInvariant(p2, 3);
    }
}
