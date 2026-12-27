package com.tomato.live;
import jakarta.annotation.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Queue driven dispatch worker. One thread, so offers are never created in parallel. */
@Component
class Dispatcher {
 static final List<OrderStatus> CLOSED=List.of(OrderStatus.DELIVERED,OrderStatus.CANCELLED);
 private final OrderRepository orders; private final RiderRepository riders; private final OfferRepository offers;
 private final ActorRepository actors; private final TransactionTemplate tx;
 private final BlockingQueue<String> queue=new LinkedBlockingQueue<>();
 private Thread worker;
 @Value("${app.dispatch.offer-seconds}") private int offerSeconds;
 @Value("${app.dispatch.radius-km}") private double radiusKm;
 Dispatcher(OrderRepository orders,RiderRepository riders,OfferRepository offers,ActorRepository actors,PlatformTransactionManager tm){
  this.orders=orders;this.riders=riders;this.offers=offers;this.actors=actors;this.tx=new TransactionTemplate(tm);
 }
 @PostConstruct void start(){
  worker=new Thread(()->{
   while(!Thread.currentThread().isInterrupted()){
    try{String id=queue.take(); tx.executeWithoutResult(s->offer(id));}
    catch(InterruptedException e){return;}
    catch(Exception e){org.slf4j.LoggerFactory.getLogger(Dispatcher.class).error("Dispatch failed",e);}
   }
  },"dispatcher");
  worker.setDaemon(true); worker.start();
 }
 @PreDestroy void stop(){worker.interrupt();}
 /** Picks up new, expired and previously unservable orders. */
 @Scheduled(fixedDelay=1000) void sweep(){
  for(OrderEntity o:orders.findByStatusAndAssignedRiderIdIsNull(OrderStatus.READY))
   if(!queue.contains(o.getId()))queue.add(o.getId());
 }
 static boolean pending(OfferEntity x){return !x.isExpired()&&x.getAcceptedAt()==null&&x.getExpiresAt().isAfter(Instant.now());}
 long load(String riderId){return orders.findByAssignedRiderIdAndStatusNotIn(riderId,CLOSED).size();}
 private void offer(String orderId){
  OrderEntity o=orders.findForUpdate(orderId).orElse(null);
  if(o==null||o.getStatus()!=OrderStatus.READY||o.getAssignedRiderId()!=null)return;
  List<OfferEntity> previous=offers.findByOrderId(orderId);
  if(previous.stream().anyMatch(Dispatcher::pending))return;
  previous.forEach(OfferEntity::expire); offers.saveAll(previous);
  ActorEntity from=actors.findById(o.getRestaurantId()).orElse(null);
  Instant alive=Instant.now().minusSeconds(60);
  Map<String,Instant> offered=new HashMap<>(); previous.forEach(x->offered.put(x.getRiderId(),x.getExpiresAt()));
  riders.findAll().stream()
   .filter(r->r.getStatus()!=RiderStatus.OFFLINE&&r.getLastSeen()!=null&&r.getLastSeen().isAfter(alive))
   .filter(r->from==null||km(r.getLatitude(),r.getLongitude(),from.getLat(),from.getLng())<=radiusKm)
   .filter(r->load(r.getId())+offers.findByRiderId(r.getId()).stream().filter(Dispatcher::pending).count()<r.getCapacity())
   // riders not yet offered come first (nearest), then the one asked longest ago
   .min(Comparator.<RiderEntity,Instant>comparing(r->offered.getOrDefault(r.getId(),Instant.EPOCH))
     .thenComparingDouble(r->from==null?0:km(r.getLatitude(),r.getLongitude(),from.getLat(),from.getLng())))
   .ifPresent(r->{
     Instant until=Instant.now().plusSeconds(offerSeconds);
     OfferEntity x=previous.stream().filter(p->p.getRiderId().equals(r.getId())).findFirst()
       .orElseGet(()->new OfferEntity(orderId,r.getId(),until));
     x.renew(until); offers.save(x);
   });
 }
 static double km(double a,double b,double c,double d){
  double p=Math.PI/180,x=(d-b)*p*Math.cos((a+c)*p/2),y=(c-a)*p; return 6371*Math.sqrt(x*x+y*y);
 }
}
