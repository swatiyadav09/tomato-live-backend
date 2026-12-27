package com.tomato.live;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import java.util.*;
interface OrderRepository extends JpaRepository<OrderEntity,String>{
 @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select o from OrderEntity o where o.id=:id")
 Optional<OrderEntity> findForUpdate(@Param("id") String id);
 List<OrderEntity> findByStatusAndAssignedRiderIdIsNull(OrderStatus status);
 List<OrderEntity> findByAssignedRiderIdAndStatusNotIn(String riderId,Collection<OrderStatus> statuses);
}
interface RiderRepository extends JpaRepository<RiderEntity,String>{
 @Lock(LockModeType.PESSIMISTIC_WRITE) @Query("select r from RiderEntity r where r.id=:id")
 Optional<RiderEntity> findForUpdate(@Param("id") String id);
}
interface OfferRepository extends JpaRepository<OfferEntity,String>{
 List<OfferEntity> findByRiderId(String riderId);
 List<OfferEntity> findByOrderId(String orderId);
}
interface IdempotencyRepository extends JpaRepository<IdempotencyEntity,String>{}
interface PaymentEventRepository extends JpaRepository<PaymentEventEntity,String>{}
interface ActorRepository extends JpaRepository<ActorEntity,String>{}
