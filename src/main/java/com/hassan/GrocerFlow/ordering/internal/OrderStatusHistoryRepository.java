package com.hassan.GrocerFlow.ordering.internal;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

public interface OrderStatusHistoryRepository extends JpaRepository<OrderStatusHistory, Long> {

    List<OrderStatusHistory> findByOrderIdOrderByOccurredAtAscIdAsc(UUID orderId);

    List<OrderStatusHistory> findByOrderIdInOrderByOccurredAtAscIdAsc(Collection<UUID> orderIds);
}
