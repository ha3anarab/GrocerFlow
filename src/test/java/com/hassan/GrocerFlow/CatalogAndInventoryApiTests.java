package com.hassan.GrocerFlow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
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
class CatalogAndInventoryApiTests {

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
        jdbcTemplate.execute("TRUNCATE TABLE reservations, stock_movements, stock, products, categories RESTART IDENTITY CASCADE");
    }

    @Test
    void categoryLifecycle_createListAndDuplicateConflict() throws Exception {
        String body = """
            {"name": "Fresh Produce", "description": "Fruits and vegetables"}
            """;

        mockMvc.perform(post("/api/v1/categories")
                .contentType(APPLICATION_JSON)
                .content(body))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.id").isNumber())
            .andExpect(jsonPath("$.name").value("Fresh Produce"))
            .andExpect(jsonPath("$.createdAt").isNotEmpty())
            .andExpect(jsonPath("$.updatedAt").isNotEmpty());

        mockMvc.perform(post("/api/v1/categories")
                .contentType(APPLICATION_JSON)
                .content(body))
            .andExpect(status().isConflict());

        mockMvc.perform(get("/api/v1/categories"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[*].name", hasItem("Fresh Produce")));
    }

    @Test
    void productLifecycle_createFilterGetAndErrorCases() throws Exception {
        long dairyId = createCategory("Dairy & Eggs");
        long bakeryId = createCategory("Bakery");

        String milkJson = """
            {
              "categoryId": %d,
              "sku": "MILK-1L-001",
              "name": "Whole Milk 1L",
              "description": "Fresh organic milk",
              "unitPrice": 2.49
            }
            """.formatted(dairyId);

        MvcResult createdMilk = mockMvc.perform(post("/api/v1/products")
                .contentType(APPLICATION_JSON)
                .content(milkJson))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.sku").value("MILK-1L-001"))
            .andExpect(jsonPath("$.categoryId").value(dairyId))
            .andExpect(jsonPath("$.categoryName").value("Dairy & Eggs"))
            .andExpect(jsonPath("$.active").value(true))
            .andExpect(jsonPath("$.createdAt").isNotEmpty())
            .andExpect(jsonPath("$.updatedAt").isNotEmpty())
            .andReturn();

        long milkId = ((Number) JsonPath.read(createdMilk.getResponse().getContentAsString(), "$.id")).longValue();

        String breadJson = """
            {
              "categoryId": %d,
              "sku": "BREAD-001",
              "name": "Sourdough Loaf",
              "description": "Artisan sourdough",
              "unitPrice": 3.50
            }
            """.formatted(bakeryId);

        mockMvc.perform(post("/api/v1/products")
                .contentType(APPLICATION_JSON)
                .content(breadJson))
            .andExpect(status().isCreated());

        // Duplicate SKU -> 409
        mockMvc.perform(post("/api/v1/products")
                .contentType(APPLICATION_JSON)
                .content(milkJson))
            .andExpect(status().isConflict());

        // Missing category -> 404
        mockMvc.perform(post("/api/v1/products")
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "categoryId": 999999,
                      "sku": "GHOST-001",
                      "name": "Ghost Item",
                      "unitPrice": 1.00
                    }
                    """))
            .andExpect(status().isNotFound());

        // List all & filter by categoryId
        mockMvc.perform(get("/api/v1/products"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$[*].sku", hasItem("MILK-1L-001")))
            .andExpect(jsonPath("$[*].sku", hasItem("BREAD-001")));

        mockMvc.perform(get("/api/v1/products").param("categoryId", String.valueOf(dairyId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1)))
            .andExpect(jsonPath("$[0].sku").value("MILK-1L-001"));

        // Get by id & missing id
        mockMvc.perform(get("/api/v1/products/{id}", milkId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.name").value("Whole Milk 1L"));

        mockMvc.perform(get("/api/v1/products/999999"))
            .andExpect(status().isNotFound());
    }

    @Test
    void inventoryLifecycle_initializeGetAndErrorCases() throws Exception {
        long categoryId = createCategory("Beverages");
        long productId = createProduct(categoryId, "JUICE-001", "Orange Juice", "3.20");

        String initJson = """
            {"productId": %d, "initialQuantity": 25}
            """.formatted(productId);

        mockMvc.perform(post("/api/v1/inventory")
                .contentType(APPLICATION_JSON)
                .content(initJson))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.productId").value(productId))
            .andExpect(jsonPath("$.quantityOnHand").value(25))
            .andExpect(jsonPath("$.version").value(0))
            .andExpect(jsonPath("$.updatedAt").isNotEmpty());

        mockMvc.perform(get("/api/v1/inventory/{productId}", productId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(25));

        // Duplicate initialization -> 409
        mockMvc.perform(post("/api/v1/inventory")
                .contentType(APPLICATION_JSON)
                .content(initJson))
            .andExpect(status().isConflict());

        // Non-existent product -> 404 (ADR-003 cross-module check)
        mockMvc.perform(post("/api/v1/inventory")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": 999999, "initialQuantity": 10}
                    """))
            .andExpect(status().isNotFound());
    }

    @Test
    void validationErrors_returnBadRequestWithFields() throws Exception {
        mockMvc.perform(post("/api/v1/categories")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"name": "   "}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.name").exists());

        mockMvc.perform(post("/api/v1/products")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"categoryId": 1, "sku": "BAD-PRICE", "name": "Bad Price", "unitPrice": -1.00}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.unitPrice").exists());

        mockMvc.perform(post("/api/v1/inventory")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": 1, "initialQuantity": -5}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.fields.initialQuantity").exists());
    }

    @Test
    void categoryUpdate_happyPathDuplicateConflictAndNotFound() throws Exception {
        long produceId = createCategory("Produce");
        createCategory("Bakery");

        mockMvc.perform(put("/api/v1/categories/{id}", produceId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"name": "Fresh Produce", "description": "Updated description"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.id").value(produceId))
            .andExpect(jsonPath("$.name").value("Fresh Produce"))
            .andExpect(jsonPath("$.description").value("Updated description"));

        // Duplicate name -> 409
        mockMvc.perform(put("/api/v1/categories/{id}", produceId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"name": "bakery", "description": "Conflict"}
                    """))
            .andExpect(status().isConflict());

        // Missing category -> 404
        mockMvc.perform(put("/api/v1/categories/999999")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"name": "Nonexistent"}
                    """))
            .andExpect(status().isNotFound());
    }

    @Test
    void productUpdateAndDeactivateReactivate_lifecycleAndFilters() throws Exception {
        long dairyId = createCategory("Dairy");
        long bakeryId = createCategory("Bakery");
        long milkId = createProduct(dairyId, "MILK-001", "Whole Milk", "2.40");
        createProduct(bakeryId, "BREAD-001", "Sourdough", "3.50");

        // Update product (keep same SKU, change category/name/description/price)
        mockMvc.perform(put("/api/v1/products/{id}", milkId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "categoryId": %d,
                      "sku": "MILK-001",
                      "name": "Organic Milk 1L",
                      "description": "Updated organic milk",
                      "unitPrice": 2.95
                    }
                    """.formatted(bakeryId)))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.categoryId").value(bakeryId))
            .andExpect(jsonPath("$.categoryName").value("Bakery"))
            .andExpect(jsonPath("$.name").value("Organic Milk 1L"))
            .andExpect(jsonPath("$.unitPrice").value(2.95));

        // Duplicate SKU on update -> 409
        mockMvc.perform(put("/api/v1/products/{id}", milkId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "categoryId": %d,
                      "sku": "BREAD-001",
                      "name": "Conflict SKU",
                      "unitPrice": 1.00
                    }
                    """.formatted(bakeryId)))
            .andExpect(status().isConflict());

        // Missing product -> 404
        mockMvc.perform(put("/api/v1/products/999999")
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "categoryId": %d,
                      "sku": "NOPE-001",
                      "name": "Missing",
                      "unitPrice": 1.00
                    }
                    """.formatted(bakeryId)))
            .andExpect(status().isNotFound());

        // Missing category -> 404
        mockMvc.perform(put("/api/v1/products/{id}", milkId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {
                      "categoryId": 999999,
                      "sku": "MILK-001",
                      "name": "Missing Cat",
                      "unitPrice": 1.00
                    }
                    """))
            .andExpect(status().isNotFound());

        // Deactivate -> excluded from default list, included when includeInactive=true
        mockMvc.perform(patch("/api/v1/products/{id}/deactivate", milkId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.active").value(false));

        mockMvc.perform(get("/api/v1/products"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1)))
            .andExpect(jsonPath("$[0].sku").value("BREAD-001"));

        mockMvc.perform(get("/api/v1/products").param("includeInactive", "true"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)));

        mockMvc.perform(get("/api/v1/products/{id}", milkId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.active").value(false));

        // Reactivate -> back in default list
        mockMvc.perform(patch("/api/v1/products/{id}/activate", milkId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.active").value(true));

        mockMvc.perform(get("/api/v1/products"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(2)));
    }

    @Test
    void stockInitializationAndMovements_enforceLedgerInvariantI2() throws Exception {
        long categoryId = createCategory("Produce");
        long appleId = createProduct(categoryId, "APPLE-001", "Honeycrisp Apples", "4.50");
        long zeroId = createProduct(categoryId, "PEAR-001", "Pears", "3.00");

        // Initialize with 25 -> creates 1 IN movement
        mockMvc.perform(post("/api/v1/inventory")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "initialQuantity": 25}
                    """.formatted(appleId)))
            .andExpect(status().isCreated());

        // Initialize with 0 -> creates 0 movements
        mockMvc.perform(post("/api/v1/inventory")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "initialQuantity": 0}
                    """.formatted(zeroId)))
            .andExpect(status().isCreated());

        mockMvc.perform(get("/api/v1/inventory/{productId}/movements", zeroId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(0)));

        // IN +10 -> 35
        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", appleId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "IN", "quantityDelta": 10, "reference": "MANUAL:restock"}
                    """))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.type").value("IN"))
            .andExpect(jsonPath("$.quantityDelta").value(10))
            .andExpect(jsonPath("$.reference").value("MANUAL:restock"));

        // OUT -5 -> 30
        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", appleId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "OUT", "quantityDelta": -5, "reference": "MANUAL:damaged"}
                    """))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.type").value("OUT"))
            .andExpect(jsonPath("$.quantityDelta").value(-5));

        // ADJUSTMENT -3 -> 27
        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", appleId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "ADJUSTMENT", "quantityDelta": -3, "reference": "MANUAL:audit-down"}
                    """))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.quantityDelta").value(-3));

        // ADJUSTMENT +2 -> 29
        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", appleId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "ADJUSTMENT", "quantityDelta": 2, "reference": "MANUAL:audit-up"}
                    """))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.quantityDelta").value(2));

        // Verify stock quantity and version incremented (0 -> 4)
        mockMvc.perform(get("/api/v1/inventory/{productId}", appleId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(29))
            .andExpect(jsonPath("$.version").value(4));

        // Verify movement history newest-first (5 movements total)
        mockMvc.perform(get("/api/v1/inventory/{productId}/movements", appleId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(5)))
            .andExpect(jsonPath("$[0].reference").value("MANUAL:audit-up"))
            .andExpect(jsonPath("$[4].reference").value("INIT:APPLE-001"));

        // Verify Invariant I2: SUM(quantity_delta) == quantity_on_hand
        Integer deltaSum = jdbcTemplate.queryForObject(
            "SELECT COALESCE(SUM(quantity_delta), 0) FROM stock_movements WHERE product_id = ?",
            Integer.class,
            appleId
        );
        Integer quantityOnHand = jdbcTemplate.queryForObject(
            "SELECT quantity_on_hand FROM stock WHERE product_id = ?",
            Integer.class,
            appleId
        );
        assertThat(deltaSum).isEqualTo(29).isEqualTo(quantityOnHand);
    }

    @Test
    void stockMovements_errorCasesReturnExpectedProblemDetails() throws Exception {
        long categoryId = createCategory("Snacks");
        long chipsId = createProduct(categoryId, "CHIPS-001", "Sea Salt Chips", "2.10");

        mockMvc.perform(post("/api/v1/inventory")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"productId": %d, "initialQuantity": 5}
                    """.formatted(chipsId)))
            .andExpect(status().isCreated());

        // Insufficient stock (OUT -6 on 5) -> 409, stock & movement count unchanged
        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", chipsId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "OUT", "quantityDelta": -6, "reference": "MANUAL:too-much"}
                    """))
            .andExpect(status().isConflict());

        // Insufficient stock (ADJUSTMENT -6 on 5) -> 409
        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", chipsId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "ADJUSTMENT", "quantityDelta": -6}
                    """))
            .andExpect(status().isConflict());

        mockMvc.perform(get("/api/v1/inventory/{productId}", chipsId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.quantityOnHand").value(5));

        mockMvc.perform(get("/api/v1/inventory/{productId}/movements", chipsId))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$", hasSize(1)));

        // Sign mismatches & RELEASE -> 400
        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", chipsId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "IN", "quantityDelta": 0}
                    """))
            .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", chipsId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "OUT", "quantityDelta": 3}
                    """))
            .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", chipsId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "ADJUSTMENT", "quantityDelta": 0}
                    """))
            .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/inventory/{productId}/movements", chipsId)
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "RELEASE", "quantityDelta": 2}
                    """))
            .andExpect(status().isBadRequest());

        // Missing stock -> 404
        mockMvc.perform(post("/api/v1/inventory/999999/movements")
                .contentType(APPLICATION_JSON)
                .content("""
                    {"type": "IN", "quantityDelta": 5}
                    """))
            .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/inventory/999999/movements"))
            .andExpect(status().isNotFound());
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
}
