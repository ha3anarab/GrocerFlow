package com.hassan.GrocerFlow.catalog;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;

public interface CatalogApi {

    boolean existsById(Long productId);

    Optional<ProductSummary> findProductById(Long productId);

    Map<Long, ProductSummary> findProductsByIds(Collection<Long> productIds);
}
