package com.hassan.GrocerFlow.inventory.internal;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {

    @Query("""
        select new com.hassan.GrocerFlow.inventory.internal.ActiveReservation(r.id, r.productId, r.quantity)
          from Reservation r
         where r.orderId = :orderId
           and r.status = :status
         order by r.productId asc
        """)
    List<ActiveReservation> findProjectionsByOrderIdAndStatusOrderByProductIdAsc(
        @Param("orderId") UUID orderId,
        @Param("status") ReservationStatus status
    );

    @Modifying(flushAutomatically = true, clearAutomatically = false)
    @Query(value = """
        UPDATE reservations
           SET status = 'RELEASED',
               released_at = now()
         WHERE id = :id
           AND status = 'ACTIVE'
        """, nativeQuery = true)
    int markReleasedIfActive(@Param("id") Long id);

    @Modifying(flushAutomatically = true, clearAutomatically = false)
    @Query(value = """
        INSERT INTO reservations (order_id, product_id, quantity, status, released_at)
        VALUES (:orderId, :productId, :delta, 'ACTIVE', NULL)
        ON CONFLICT (order_id, product_id) DO UPDATE
           SET quantity = CASE
                   WHEN reservations.status = 'ACTIVE' THEN reservations.quantity + EXCLUDED.quantity
                   ELSE EXCLUDED.quantity
               END,
               status = 'ACTIVE',
               released_at = NULL
        """, nativeQuery = true)
    int upsertOrReactivateActive(
        @Param("orderId") UUID orderId,
        @Param("productId") Long productId,
        @Param("delta") int delta
    );

    @Modifying(flushAutomatically = true, clearAutomatically = false)
    @Query(value = """
        UPDATE reservations
           SET quantity = CASE
                   WHEN quantity > :releaseQuantity THEN quantity - :releaseQuantity
                   ELSE quantity
               END,
               status = CASE
                   WHEN quantity = :releaseQuantity THEN 'RELEASED'
                   ELSE 'ACTIVE'
               END,
               released_at = CASE
                   WHEN quantity = :releaseQuantity THEN now()
                   ELSE NULL
               END
         WHERE order_id = :orderId
           AND product_id = :productId
           AND status = 'ACTIVE'
           AND quantity >= :releaseQuantity
        """, nativeQuery = true)
    int decrementOrReleaseActive(
        @Param("orderId") UUID orderId,
        @Param("productId") Long productId,
        @Param("releaseQuantity") int releaseQuantity
    );
}
