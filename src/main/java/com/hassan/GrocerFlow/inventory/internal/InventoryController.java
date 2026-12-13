package com.hassan.GrocerFlow.inventory.internal;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/inventory")
public class InventoryController {

    private final InventoryService inventoryService;

    public InventoryController(InventoryService inventoryService) {
        this.inventoryService = inventoryService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public StockResponse initializeStock(@Valid @RequestBody InitializeStockRequest request) {
        return inventoryService.initializeStock(request);
    }

    @GetMapping("/{productId}")
    public StockResponse getStock(@PathVariable Long productId) {
        return inventoryService.getStockByProductId(productId);
    }
}
