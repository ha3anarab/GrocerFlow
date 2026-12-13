package com.hassan.GrocerFlow.inventory.internal;

import com.hassan.GrocerFlow.catalog.CatalogApi;
import com.hassan.GrocerFlow.inventory.InventoryApi;
import com.hassan.GrocerFlow.inventory.StockSummary;
import com.hassan.GrocerFlow.shared.ConflictException;
import com.hassan.GrocerFlow.shared.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Service
@Transactional(readOnly = true)
public class InventoryService implements InventoryApi {

    private final StockRepository stockRepository;
    private final CatalogApi catalogApi;

    public InventoryService(StockRepository stockRepository, CatalogApi catalogApi) {
        this.stockRepository = stockRepository;
        this.catalogApi = catalogApi;
    }

    @Transactional
    public StockResponse initializeStock(InitializeStockRequest request) {
        Long productId = request.productId();
        if (!catalogApi.existsById(productId)) {
            throw new ResourceNotFoundException("Product not found: " + productId);
        }
        if (stockRepository.existsByProductId(productId)) {
            throw new ConflictException("Stock already initialized for product: " + productId);
        }
        Stock saved = stockRepository.save(
            Stock.builder()
                .productId(productId)
                .quantityOnHand(request.initialQuantity())
                .build()
        );
        return StockResponse.from(saved);
    }

    public StockResponse getStockByProductId(Long productId) {
        return stockRepository.findByProductId(productId)
            .map(StockResponse::from)
            .orElseThrow(() -> new ResourceNotFoundException("Stock not found for product: " + productId));
    }

    @Override
    public Optional<StockSummary> findByProductId(Long productId) {
        return stockRepository.findByProductId(productId)
            .map(s -> new StockSummary(
                s.getId(),
                s.getProductId(),
                s.getQuantityOnHand(),
                s.getVersion(),
                s.getUpdatedAt()
            ));
    }
}
