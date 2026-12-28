package com.hassan.GrocerFlow.inventory.internal;

import com.hassan.GrocerFlow.catalog.CatalogApi;
import com.hassan.GrocerFlow.catalog.ProductSummary;
import com.hassan.GrocerFlow.inventory.InventoryApi;
import com.hassan.GrocerFlow.inventory.ReservationDelta;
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

    @Override
    @Transactional
    public void releaseForOrder(UUID orderId, String reference) {
        if (orderId == null) {
            throw new IllegalArgumentException("Order id must not be null");
        }
        if (reference == null || reference.isBlank()) {
            throw new IllegalArgumentException("Release reference must not be null or blank");
        }
        String normalizedReference = reference.trim();
        if (normalizedReference.length() > 100) {
            throw new IllegalArgumentException("Release reference must not exceed 100 characters");
        }

        List<ActiveReservation> activeReservations =
            reservationRepository.findProjectionsByOrderIdAndStatusOrderByProductIdAsc(
                orderId,
                ReservationStatus.ACTIVE
            );

        if (activeReservations.isEmpty()) {
            log.debug("No active reservations to release for order {}", orderId);
            return;
        }

        List<Long> productIds = activeReservations.stream()
            .map(ActiveReservation::productId)
            .toList();

        Map<Long, Long> stockIdByProductId = new HashMap<>();
        for (StockIdMapping row : stockRepository.findStockIdsByProductIdIn(productIds)) {
            stockIdByProductId.put(row.productId(), row.id());
        }

        for (ActiveReservation reservation : activeReservations) {
            if (!stockIdByProductId.containsKey(reservation.productId())) {
                throw new IllegalStateException(
                    "Stock record missing for product " + reservation.productId() + " while releasing order " + orderId
                );
            }
        }

        List<StockMovement> movements = new ArrayList<>(activeReservations.size());

        for (ActiveReservation reservation : activeReservations) {
            int releasedRows = reservationRepository.markReleasedIfActive(reservation.id());
            if (releasedRows != 1) {
                log.warn(
                    "Release conflict for order {}: reservation {} (product {}) already released",
                    orderId, reservation.id(), reservation.productId()
                );
                throw new ConflictException("Reservation already released for order " + orderId);
            }

            int updatedStockRows = stockRepository.incrementStock(reservation.productId(), reservation.quantity());
            if (updatedStockRows != 1) {
                throw new IllegalStateException(
                    "Stock record missing for product " + reservation.productId() + " while releasing order " + orderId
                );
            }

            Stock stockRef = stockRepository.getReferenceById(stockIdByProductId.get(reservation.productId()));
            movements.add(
                StockMovement.builder()
                    .stock(stockRef)
                    .productId(reservation.productId())
                    .type(MovementType.RELEASE)
                    .quantityDelta(reservation.quantity())
                    .reference(normalizedReference)
                    .build()
            );
        }

        stockMovementRepository.saveAllAndFlush(movements);
    }

    @Override
    @Transactional
    public void adjustReservationsForOrder(UUID orderId, List<ReservationDelta> deltas, String reference) {
        if (orderId == null) {
            throw new IllegalArgumentException("Order id must not be null");
        }
        if (deltas == null) {
            throw new IllegalArgumentException("Reservation deltas must not be null");
        }
        if (reference == null || reference.isBlank()) {
            throw new IllegalArgumentException("Adjustment reference must not be null or blank");
        }
        String normalizedReference = reference.trim();
        if (normalizedReference.length() > 100) {
            throw new IllegalArgumentException("Adjustment reference must not exceed 100 characters");
        }

        Set<Long> seenProducts = new HashSet<>();
        for (ReservationDelta item : deltas) {
            if (item == null) {
                throw new IllegalArgumentException("Reservation delta must not be null");
            }
            if (!seenProducts.add(item.productId())) {
                throw new IllegalArgumentException("Duplicate product in reservation deltas: " + item.productId());
            }
        }

        List<ReservationDelta> sortedDeltas = deltas.stream()
            .filter(item -> item.delta() != 0)
            .sorted(Comparator.comparing(ReservationDelta::productId))
            .toList();

        if (sortedDeltas.isEmpty()) {
            log.debug("No non-zero reservation deltas to apply for order {}", orderId);
            return;
        }

        List<Long> productIds = sortedDeltas.stream()
            .map(ReservationDelta::productId)
            .toList();

        Map<Long, Long> stockIdByProductId = new HashMap<>();
        for (StockIdMapping row : stockRepository.findStockIdsByProductIdIn(productIds)) {
            stockIdByProductId.put(row.productId(), row.id());
        }

        for (ReservationDelta item : sortedDeltas) {
            if (item.delta() > 0 && !stockIdByProductId.containsKey(item.productId())) {
                log.warn(
                    "Reservation adjustment rejected for order {}: stock not initialized for product {}",
                    orderId, item.productId()
                );
                throw insufficientStock(item.productId());
            }
        }

        List<StockMovement> movements = new ArrayList<>(sortedDeltas.size());

        for (ReservationDelta item : sortedDeltas) {
            Long productId = item.productId();
            int delta = item.delta();

            if (delta > 0) {
                int upserted = reservationRepository.upsertOrReactivateActive(orderId, productId, delta);
                if (upserted != 1) {
                    throw new IllegalStateException(
                        "Failed to upsert active reservation for product " + productId + " on order " + orderId
                    );
                }

                int updated = stockRepository.decrementIfAvailable(productId, delta);
                if (updated == 0) {
                    int available = stockRepository.findQuantityOnHandByProductId(productId).orElse(0);
                    log.info(
                        "Reservation adjustment rejected for order {}: product {} delta=+{} available={}",
                        orderId, productId, delta, available
                    );
                    throw insufficientStock(productId);
                }

                Stock stockRef = stockRepository.getReferenceById(stockIdByProductId.get(productId));
                movements.add(
                    StockMovement.builder()
                        .stock(stockRef)
                        .productId(productId)
                        .type(MovementType.OUT)
                        .quantityDelta(-delta)
                        .reference(normalizedReference)
                        .build()
                );
            } else {
                int releaseQuantity = -delta;
                int adjustedRows = reservationRepository.decrementOrReleaseActive(orderId, productId, releaseQuantity);
                if (adjustedRows != 1) {
                    log.warn(
                        "Reservation adjustment rejected for order {}: active reservation insufficient or missing for product {}",
                        orderId, productId
                    );
                    throw new ConflictException(
                        "Active reservation insufficient or missing for product " + productId + " on order " + orderId
                    );
                }

                Long stockId = stockIdByProductId.get(productId);
                if (stockId == null) {
                    throw new IllegalStateException(
                        "Stock record missing for product " + productId + " while adjusting order " + orderId
                    );
                }

                int updatedStockRows = stockRepository.incrementStock(productId, releaseQuantity);
                if (updatedStockRows != 1) {
                    throw new IllegalStateException(
                        "Stock record missing for product " + productId + " while adjusting order " + orderId
                    );
                }

                Stock stockRef = stockRepository.getReferenceById(stockId);
                movements.add(
                    StockMovement.builder()
                        .stock(stockRef)
                        .productId(productId)
                        .type(MovementType.RELEASE)
                        .quantityDelta(releaseQuantity)
                        .reference(normalizedReference)
                        .build()
                );
            }
        }

        stockMovementRepository.saveAllAndFlush(movements);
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
