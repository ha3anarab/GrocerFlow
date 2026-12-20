package com.hassan.GrocerFlow.inventory.internal;

import com.hassan.GrocerFlow.catalog.CatalogApi;
import com.hassan.GrocerFlow.catalog.ProductSummary;
import com.hassan.GrocerFlow.inventory.InventoryApi;
import com.hassan.GrocerFlow.inventory.ReservationLine;
import com.hassan.GrocerFlow.inventory.StockSummary;
import com.hassan.GrocerFlow.shared.BadRequestException;
import com.hassan.GrocerFlow.shared.ConflictException;
import com.hassan.GrocerFlow.shared.ResourceNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Service
@Transactional(readOnly = true)
public class InventoryService implements InventoryApi {

    private static final Logger log = LoggerFactory.getLogger(InventoryService.class);

    private final StockRepository stockRepository;
    private final StockMovementRepository stockMovementRepository;
    private final ReservationRepository reservationRepository;
    private final CatalogApi catalogApi;

    public InventoryService(
        StockRepository stockRepository,
        StockMovementRepository stockMovementRepository,
        ReservationRepository reservationRepository,
        CatalogApi catalogApi
    ) {
        this.stockRepository = stockRepository;
        this.stockMovementRepository = stockMovementRepository;
        this.reservationRepository = reservationRepository;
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
    @Transactional
    public void reserveForOrder(UUID orderId, List<ReservationLine> lines) {
        if (orderId == null) {
            throw new IllegalArgumentException("Order id must not be null");
        }
        if (lines == null || lines.isEmpty()) {
            throw new IllegalArgumentException("Reservation lines must not be empty");
        }

        Set<Long> seenProducts = new HashSet<>();
        for (ReservationLine line : lines) {
            if (line == null) {
                throw new IllegalArgumentException("Reservation line must not be null");
            }
            if (!seenProducts.add(line.productId())) {
                throw new IllegalArgumentException("Duplicate product in reservation lines: " + line.productId());
            }
        }

        List<ReservationLine> sortedLines = lines.stream()
            .sorted(Comparator.comparing(ReservationLine::productId))
            .toList();

        List<Long> productIds = sortedLines.stream()
            .map(ReservationLine::productId)
            .toList();

        Map<Long, Long> stockIdByProductId = new HashMap<>();
        for (StockIdMapping row : stockRepository.findStockIdsByProductIdIn(productIds)) {
            stockIdByProductId.put(row.productId(), row.id());
        }

        for (ReservationLine line : sortedLines) {
            if (!stockIdByProductId.containsKey(line.productId())) {
                log.warn("Reservation rejected for order {}: stock not initialized for product {}", orderId, line.productId());
                throw insufficientStock(line.productId());
            }
        }

        String orderReference = "ORDER:" + orderId;
        List<StockMovement> movements = new ArrayList<>(sortedLines.size());
        List<Reservation> reservations = new ArrayList<>(sortedLines.size());

        for (ReservationLine line : sortedLines) {
            int updated = stockRepository.decrementIfAvailable(line.productId(), line.quantity());
            if (updated == 0) {
                // Exact availability is logged for ops only; never returned to the client (stock levels are business-sensitive).
                int available = stockRepository.findQuantityOnHandByProductId(line.productId()).orElse(0);
                log.info(
                    "Reservation rejected for order {}: product {} requested={} available={}",
                    orderId, line.productId(), line.quantity(), available
                );
                throw insufficientStock(line.productId());
            }

            Stock stockRef = stockRepository.getReferenceById(stockIdByProductId.get(line.productId()));
            movements.add(
                StockMovement.builder()
                    .stock(stockRef)
                    .productId(line.productId())
                    .type(MovementType.OUT)
                    .quantityDelta(-line.quantity())
                    .reference(orderReference)
                    .build()
            );
            reservations.add(Reservation.createActive(orderId, line.productId(), line.quantity()));
        }

        stockMovementRepository.saveAllAndFlush(movements);
        reservationRepository.saveAllAndFlush(reservations);
    }

    private static ConflictException insufficientStock(Long productId) {
        return new ConflictException("Insufficient stock for product " + productId);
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
