package com.hassan.GrocerFlow.inventory.internal;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface StockRepository extends JpaRepository<Stock, Long> {

    Optional<Stock> findByProductId(Long productId);

    boolean existsByProductId(Long productId);

    @Query("select new com.hassan.GrocerFlow.inventory.internal.StockIdMapping(s.productId, s.id) from Stock s where s.productId in :productIds")
    List<StockIdMapping> findStockIdsByProductIdIn(@Param("productIds") Collection<Long> productIds);

    @Query("select s.quantityOnHand from Stock s where s.productId = :productId")
    Optional<Integer> findQuantityOnHandByProductId(@Param("productId") Long productId);

    @Modifying(flushAutomatically = true, clearAutomatically = false)
    @Query(value = """
        UPDATE stock
           SET quantity_on_hand = quantity_on_hand - :quantity,
               version = version + 1,
               updated_at = now()
         WHERE product_id = :productId
           AND quantity_on_hand >= :quantity
        """, nativeQuery = true)
    int decrementIfAvailable(@Param("productId") Long productId, @Param("quantity") int quantity);

    @Modifying(flushAutomatically = true, clearAutomatically = false)
    @Query(value = """
        UPDATE stock
           SET quantity_on_hand = quantity_on_hand + :quantity,
               version = version + 1,
               updated_at = now()
         WHERE product_id = :productId
        """, nativeQuery = true)
    int incrementStock(@Param("productId") Long productId, @Param("quantity") int quantity);
}
