package com.hassan.GrocerFlow.ordering.internal;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<Order, UUID> {

    @Query("select distinct o from Order o left join fetch o.items where o.id = :id")
    Optional<Order> findByIdWithItems(UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.id = :id")
    Optional<Order> findByIdForUpdate(UUID id);

    @Query("select distinct o from Order o left join fetch o.items where o.idempotencyKey = :idempotencyKey")
    Optional<Order> findByIdempotencyKeyWithItems(String idempotencyKey);

    @Query("select distinct o from Order o left join fetch o.items order by o.createdAt desc, o.id desc")
    List<Order> findAllWithItems();

    @Query("select distinct o from Order o left join fetch o.items where o.status = :status order by o.createdAt desc, o.id desc")
    List<Order> findAllByStatusWithItems(OrderStatus status);

    @Query("select distinct o from Order o left join fetch o.items where o.customerId = :customerId order by o.createdAt desc, o.id desc")
    List<Order> findAllByCustomerIdWithItems(Long customerId);

    @Query("select distinct o from Order o left join fetch o.items where o.status = :status and o.customerId = :customerId order by o.createdAt desc, o.id desc")
    List<Order> findAllByStatusAndCustomerIdWithItems(OrderStatus status, Long customerId);
}
