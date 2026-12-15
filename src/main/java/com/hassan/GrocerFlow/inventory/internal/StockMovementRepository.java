package com.hassan.GrocerFlow.inventory.internal;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface StockMovementRepository extends JpaRepository<StockMovement, Long> {

    @Query("select m from StockMovement m join fetch m.stock where m.productId = :productId order by m.occurredAt desc, m.id desc")
    List<StockMovement> findByProductIdWithStockOrderByOccurredAtDescIdDesc(Long productId);

    @Query("select coalesce(sum(m.quantityDelta), 0) from StockMovement m where m.productId = :productId")
    int sumQuantityDeltaByProductId(Long productId);
}
