package com.hassan.GrocerFlow.catalog.internal;

import com.hassan.GrocerFlow.catalog.CatalogApi;
import com.hassan.GrocerFlow.catalog.ProductSummary;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;

@Service
@Transactional(readOnly = true)
public class CatalogFacade implements CatalogApi {

    private final ProductService productService;

    public CatalogFacade(ProductService productService) {
        this.productService = productService;
    }

    @Override
    public boolean existsById(Long productId) {
        return productService.existsById(productId);
    }

    @Override
    public Optional<ProductSummary> findProductById(Long productId) {
        return productService.findProductSummaryById(productId);
    }

    @Override
    public Map<Long, ProductSummary> findProductsByIds(Collection<Long> productIds) {
        return productService.findProductSummariesByIds(productIds);
    }
}
