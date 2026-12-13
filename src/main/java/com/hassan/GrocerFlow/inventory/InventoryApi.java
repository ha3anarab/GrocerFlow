package com.hassan.GrocerFlow.inventory;

import java.util.Optional;

public interface InventoryApi {

    Optional<StockSummary> findByProductId(Long productId);
}
