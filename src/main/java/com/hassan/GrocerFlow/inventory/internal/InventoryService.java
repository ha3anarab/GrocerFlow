package com.hassan.GrocerFlow.inventory.internal;

import com.hassan.GrocerFlow.catalog.CatalogApi;
import com.hassan.GrocerFlow.catalog.ProductSummary;
import com.hassan.GrocerFlow.inventory.InventoryApi;
import com.hassan.GrocerFlow.inventory.StockSummary;
import com.hassan.GrocerFlow.shared.BadRequestException;
import com.hassan.GrocerFlow.shared.ConflictException;
import com.hassan.GrocerFlow.shared.ResourceNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@Transactional(readOnly = true)
public class InventoryService implements InventoryApi {

    private final StockRepository stockRepository;
    private final StockMovementRepository stockMovementRepository;
    private final CatalogApi catalogApi;

    public InventoryService(
        StockRepository stockRepository,
        StockMovementRepository stockMovementRepository,
        CatalogApi catalogApi
    ) {
        this.stockRepository = stockRepository;
        this.stockMovementRepository = stockMovementRepository;
        this.catalogApi = catalogApi;
    }

    @Transactional
    public StockResponse initializeStock(InitializeStockRequest request) {
        Long productId = request.productId();
        ProductSummary product = catalogApi.findProductById(productId)
            .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + productId));
        if (stockRepository.existsByProductId(productId)) {
            throw new ConflictException("Stock already initialized for product: " + productId);
        }
        Stock saved = stockRepository.save(
            Stock.builder()
                .productId(productId)
                .quantityOnHand(request.initialQuantity())
                .build()
        );
        if (request.initialQuantity() > 0) {
            String initReference = "INIT:" + product.sku();
            if (initReference.length() > 100) {
                initReference = initReference.substring(0, 100);
            }
            stockMovementRepository.save(
                StockMovement.builder()
                    .stock(saved)
                    .productId(productId)
                    .type(MovementType.IN)
                    .quantityDelta(request.initialQuantity())
                    .reference(initReference)
                    .build()
            );
        }
        return StockResponse.from(saved);
    }

    public StockResponse getStockByProductId(Long productId) {
        return stockRepository.findByProductId(productId)
            .map(StockResponse::from)
            .orElseThrow(() -> new ResourceNotFoundException("Stock not found for product: " + productId));
    }

    @Transactional
    public StockMovementResponse recordMovement(Long productId, RecordStockMovementRequest request) {
        validateManualMovement(request.type(), request.quantityDelta());

        Stock stock = stockRepository.findByProductId(productId)
            .orElseThrow(() -> new ResourceNotFoundException("Stock not found for product: " + productId));

        stock.applyDelta(request.quantityDelta());
        Stock savedStock = stockRepository.saveAndFlush(stock);

        String normalizedReference = (request.reference() == null || request.reference().isBlank())
            ? null
            : request.reference().trim();

        StockMovement savedMovement = stockMovementRepository.saveAndFlush(
            StockMovement.builder()
                .stock(savedStock)
                .productId(productId)
                .type(request.type())
                .quantityDelta(request.quantityDelta())
                .reference(normalizedReference)
                .build()
        );
        return StockMovementResponse.from(savedMovement);
    }

    public List<StockMovementResponse> listMovements(Long productId) {
        if (!stockRepository.existsByProductId(productId)) {
            throw new ResourceNotFoundException("Stock not found for product: " + productId);
        }
        return stockMovementRepository.findByProductIdWithStockOrderByOccurredAtDescIdDesc(productId).stream()
            .map(StockMovementResponse::from)
            .toList();
    }

    private void validateManualMovement(MovementType type, int delta) {
        switch (type) {
            case RELEASE -> throw new BadRequestException("RELEASE movements are reserved for order cancellation");
            case IN -> {
                if (delta <= 0) {
                    throw new BadRequestException("IN movement requires a positive quantityDelta");
                }
            }
            case OUT -> {
                if (delta >= 0) {
                    throw new BadRequestException("OUT movement requires a negative quantityDelta");
                }
            }
            case ADJUSTMENT -> {
                if (delta == 0) {
                    throw new BadRequestException("ADJUSTMENT movement requires a non-zero quantityDelta");
                }
            }
        }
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
