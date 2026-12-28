package com.hassan.GrocerFlow;

import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
}
