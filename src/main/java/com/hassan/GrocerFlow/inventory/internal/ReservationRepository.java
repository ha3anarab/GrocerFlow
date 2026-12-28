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
}
