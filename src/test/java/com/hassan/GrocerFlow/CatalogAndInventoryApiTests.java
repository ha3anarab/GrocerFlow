package com.hassan.GrocerFlow;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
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
        jdbcTemplate.execute("TRUNCATE TABLE stock, products, categories RESTART IDENTITY CASCADE");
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
