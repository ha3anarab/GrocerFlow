package com.hassan.GrocerFlow.inventory.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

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
    public StockResponse getStock(@PathVariable @Positive Long productId) {
        return inventoryService.getStockByProductId(productId);
    }

    @PostMapping("/{productId}/movements")
    @ResponseStatus(HttpStatus.CREATED)
    public StockMovementResponse recordMovement(
        @PathVariable @Positive Long productId,
        @Valid @RequestBody RecordStockMovementRequest request
    ) {
        return inventoryService.recordMovement(productId, request);
    }

    @GetMapping("/{productId}/movements")
    public List<StockMovementResponse> listMovements(@PathVariable @Positive Long productId) {
        return inventoryService.listMovements(productId);
    }
}
