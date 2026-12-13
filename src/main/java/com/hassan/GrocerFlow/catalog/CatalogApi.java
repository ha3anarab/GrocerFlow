package com.hassan.GrocerFlow.catalog;

import java.util.Optional;

public interface CatalogApi {

    boolean existsById(Long productId);

    Optional<ProductSummary> findProductById(Long productId);
}
