package com.tomato.live;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

@RestController
@RequestMapping("/api")
class ApiController {
 private final OrderRepository orders; private final RiderRepository riders; private final OfferRepository offers;
 private final IdempotencyRepository keys; private final PaymentEventRepository payments; private final JwtService jwt;
 private final Map<String,CopyOnWriteArrayList<SseEmitter>> streams=new ConcurrentHashMap<>();
 private final String webhookSecret;
 @org.springframework.beans.factory.annotation.Value("${app.dispatch.offer-seconds}") private int offerSeconds;
 @org.springframework.beans.factory.annotation.Value("${app.dispatch.max-riders-per-order}") private int maxRiders;
 ApiController(OrderRepository orders,RiderRepository riders,OfferRepository offers,IdempotencyRepository keys,
  PaymentEventRepository payments,JwtService jwt,
  @org.springframework.beans.factory.annotation.Value("${app.payment.webhook-secret}") String webhookSecret){
  this.orders=orders;this.riders=riders;this.offers=offers;this.keys=keys;this.payments=payments;this.jwt=jwt;this.webhookSecret=webhookSecret;
 }
 record TokenRequest(@NotBlank String username,@NotBlank String role){}
 record CreateOrder(@NotBlank String customerId,@NotBlank String restaurantId,@NotNull @DecimalMin("0.01") BigDecimal total){}
 record StatusRequest(@NotNull OrderStatus status){}
 record RiderRequest(@NotBlank String id,@NotBlank String name){}
 record LocationRequest(@DecimalMin("-90") @DecimalMax("90") double latitude,@DecimalMin("-180") @DecimalMax("180") double longitude){}
 record WebhookRequest(@NotBlank String eventId,@NotBlank String orderId,@NotBlank String status){}
 record SupportRequest(@NotBlank String question,@NotBlank String orderId){}
 @PostMapping("/auth/token") Map<String,String> token(@Valid @RequestBody TokenRequest r){
  if(!Set.of("CUSTOMER","RESTAURANT","RIDER","ADMIN").contains(r.role().toUpperCase())) throw ApiException.bad("Unsupported role");
  return Map.of("accessToken",jwt.create(r.username(),r.role().toUpperCase()),"tokenType","Bearer");
 }
 @PostMapping("/orders") @ResponseStatus(HttpStatus.CREATED) @Transactional
 Map<String,Object> create(@RequestHeader("Idempotency-Key") String key,@Valid @RequestBody CreateOrder r){
  if(key.length()>120)throw ApiException.bad("Idempotency-Key too long");
  var old=keys.findById(key); if(old.isPresent()) return view(orders.findById(old.get().getOrderId()).orElseThrow());
  OrderEntity o=orders.save(new OrderEntity(r.customerId(),r.restaurantId(),r.total()));keys.save(new IdempotencyEntity(key,o.getId()));publish(o);return view(o);
 }
 @GetMapping("/orders") List<Map<String,Object>> list(){return orders.findAll().stream().map(this::view).toList();}
 @GetMapping("/orders/{id}") Map<String,Object> get(@PathVariable String id){return view(order(id));}
 @PostMapping("/orders/{id}/status") @Transactional Map<String,Object> status(@PathVariable String id,@Valid @RequestBody StatusRequest r){
  OrderEntity o=locked(id); OrderStatus next=r.status();
  Map<OrderStatus,Set<OrderStatus>> allowed=Map.of(
   OrderStatus.PLACED,Set.of(OrderStatus.ACCEPTED,OrderStatus.CANCELLED),
   OrderStatus.ACCEPTED,Set.of(OrderStatus.READY,OrderStatus.CANCELLED),
   OrderStatus.READY,Set.of(OrderStatus.PICKED_UP,OrderStatus.CANCELLED),
   OrderStatus.PICKED_UP,Set.of(OrderStatus.DELIVERED));
  if(!allowed.getOrDefault(o.getStatus(),Set.of()).contains(next))throw ApiException.conflict("Illegal order transition: "+o.getStatus()+" -> "+next);
  o.status(next);orders.save(o);publish(o);
  if(next==OrderStatus.READY)dispatch(o);
  if(next==OrderStatus.CANCELLED||next==OrderStatus.DELIVERED){closeOffers(o.getId());release(o.getAssignedRiderId());}
  return view(o);
 }
 @PostMapping("/eval/actors") @Transactional Map<String,Object> actor(@Valid @RequestBody RiderRequest r){
  RiderEntity rider=riders.findById(r.id()).orElseGet(()->new RiderEntity(r.id(),r.name()));
  riders.save(rider);return riderView(rider);
 }
 @PostMapping("/riders/{id}/location") @Transactional Map<String,Object> location(@PathVariable String id,@Valid @RequestBody LocationRequest r){
  RiderEntity rider=riders.findById(id).orElseThrow(()->ApiException.notFound("Rider not found"));
  rider.location(r.latitude(),r.longitude());
  if(rider.getStatus()==RiderStatus.OFFLINE)rider.status(hasActiveOrder(id)?RiderStatus.BUSY:RiderStatus.AVAILABLE);riders.save(rider);return riderView(rider);
 }
 @GetMapping("/riders/{id}/offers") List<Map<String,Object>> riderOffers(@PathVariable String id){
  if(!riders.existsById(id))throw ApiException.notFound("Rider not found");
  return offers.findByRiderId(id).stream().map(this::offerView).toList();
 }
 @PostMapping("/riders/{id}/offers/{offerId}/accept") @Transactional Map<String,Object> accept(@PathVariable String id,@PathVariable String offerId){
  OfferEntity offer=offers.findById(offerId).orElseThrow(()->ApiException.notFound("Offer not found"));
  if(!offer.getRiderId().equals(id))throw ApiException.bad("Offer does not belong to this rider");
  if(offer.isExpired()||offer.getExpiresAt().isBefore(Instant.now()))throw ApiException.conflict("Offer expired");
  OrderEntity o=locked(offer.getOrderId());
  RiderEntity rider=riders.findForUpdate(id).orElseThrow(()->ApiException.notFound("Rider not found"));
  if(rider.getStatus()!=RiderStatus.AVAILABLE)throw ApiException.conflict("Rider is not available");
  if(o.getAssignedRiderId()!=null)throw ApiException.conflict("Order already assigned");
  if(o.getStatus()!=OrderStatus.READY)throw ApiException.conflict("Order is not ready");
  offer.accept();offers.save(offer);o.assign(id);orders.save(o);
  rider.status(RiderStatus.BUSY);riders.save(rider);closeOffers(o.getId());publish(o);
  return Map.of("accepted",true,"order",view(o));
 }
 @GetMapping(value="/orders/{id}/track",produces=MediaType.TEXT_EVENT_STREAM_VALUE) SseEmitter track(@PathVariable String id){
  order(id);SseEmitter emitter=new SseEmitter(0L);
  streams.computeIfAbsent(id,k->new CopyOnWriteArrayList<>()).add(emitter);
  emitter.onCompletion(()->streams.getOrDefault(id,new CopyOnWriteArrayList<>()).remove(emitter));
  emitter.onError(x->streams.getOrDefault(id,new CopyOnWriteArrayList<>()).remove(emitter));
  emitter.onTimeout(()->{streams.getOrDefault(id,new CopyOnWriteArrayList<>()).remove(emitter);emitter.complete();});
  try{emitter.send(SseEmitter.event().name("connected").data(view(order(id))));}catch(Exception e){emitter.completeWithError(e);}
  return emitter;
 }
 @PostMapping("/payments/webhook") @Transactional Map<String,Object> webhook(
  @RequestHeader("X-Signature") String signature,@RequestBody WebhookRequest r){
  String expected=hmac(r.eventId()+":"+r.orderId()+":"+r.status(),webhookSecret);
  if(!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),signature.getBytes(StandardCharsets.UTF_8)))
   throw new ApiException(HttpStatus.UNAUTHORIZED,"Invalid webhook signature");
  if(payments.existsById(r.eventId()))return Map.of("received",true,"duplicate",true);
  OrderEntity o=order(r.orderId());
  if(!"SUCCEEDED".equalsIgnoreCase(r.status()))throw ApiException.conflict("Payment was not successful");
  payments.save(new PaymentEventEntity(r.eventId(),r.orderId(),r.status()));
  return Map.of("received",true,"orderId",o.getId(),"paymentStatus","SUCCEEDED");
 }
 @PostMapping("/support/ask") Map<String,Object> support(@Valid @RequestBody SupportRequest r){
  OrderEntity o=order(r.orderId());
  String answer="Order "+o.getId()+" is currently "+o.getStatus()+".";
  String category=(o.getStatus()==OrderStatus.DELIVERED)?"COMPLETED":(o.getStatus()==OrderStatus.PLACED||o.getStatus()==OrderStatus.ACCEPTED)?"IN_PROGRESS":"CHECK_WITH_RESTAURANT";
  return Map.of("answer",answer,"classification",category,"source","database","orderId",o.getId());
 }
 private void dispatch(OrderEntity o){
  if(o.getAssignedRiderId()!=null)return;
  List<RiderEntity> available=riders.findAll().stream().filter(r->r.getStatus()==RiderStatus.AVAILABLE)
   .filter(r->r.getLastSeen()!=null&&r.getLastSeen().isAfter(Instant.now().minusSeconds(60)))
   .sorted(Comparator.comparingDouble(r->distanceKm(r.getLatitude(),r.getLongitude(),0,0))).limit(maxRiders).toList();
  List<OfferEntity> existing=offers.findByOrderId(o.getId());
  for(RiderEntity r:available){
   Instant expiry=Instant.now().plusSeconds(offerSeconds);
   OfferEntity offer=existing.stream().filter(x->x.getRiderId().equals(r.getId())).findFirst()
    .orElseGet(()->new OfferEntity(o.getId(),r.getId(),expiry));
   offer.renew(expiry);offers.save(offer);
  }
 }
 @org.springframework.scheduling.annotation.Scheduled(fixedDelay=5000)
 @Transactional void expireOffers(){
  for(OfferEntity offer:offers.findAll())if(!offer.isExpired()&&offer.getAcceptedAt()==null&&offer.getExpiresAt().isBefore(Instant.now())){offer.expire();offers.save(offer);}
  for(RiderEntity rider:riders.findAll())if(rider.getLastSeen()!=null&&rider.getLastSeen().isBefore(Instant.now().minusSeconds(60))&&rider.getStatus()!=RiderStatus.OFFLINE){rider.status(RiderStatus.OFFLINE);riders.save(rider);}
  for(OrderEntity o:orders.findByStatusAndAssignedRiderIdIsNull(OrderStatus.READY))
   if(offers.findByOrderId(o.getId()).stream().allMatch(OfferEntity::isExpired))dispatch(o);
 }
 private void closeOffers(String orderId){for(OfferEntity x:offers.findByOrderId(orderId))if(x.getAcceptedAt()==null){x.expire();offers.save(x);}}
 private boolean hasActiveOrder(String riderId){return orders.existsByAssignedRiderIdAndStatusNotIn(riderId,List.of(OrderStatus.DELIVERED,OrderStatus.CANCELLED));}
 private void release(String riderId){
  if(riderId!=null)riders.findById(riderId).ifPresent(r->{if(r.getStatus()==RiderStatus.BUSY){r.status(RiderStatus.AVAILABLE);riders.save(r);}});
 }
 private OrderEntity locked(String id){return orders.findForUpdate(id).orElseThrow(()->ApiException.notFound("Order not found"));}
 private double distanceKm(double a,double b,double c,double d){
  double p=Math.PI/180;double x=(d-b)*p*Math.cos((a+c)*p/2),y=(c-a)*p;return 6371*Math.sqrt(x*x+y*y);
 }
 private String hmac(String data,String secret){
  try{Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
   return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
  }catch(Exception e){throw new IllegalStateException(e);}
 }
 private OrderEntity order(String id){return orders.findById(id).orElseThrow(()->ApiException.notFound("Order not found"));}
 private Map<String,Object> view(OrderEntity o){Map<String,Object> m=new LinkedHashMap<>();m.put("id",o.getId());m.put("customerId",o.getCustomerId());m.put("restaurantId",o.getRestaurantId());m.put("total",o.getTotal());m.put("status",o.getStatus());m.put("assignedRiderId",o.getAssignedRiderId());m.put("createdAt",o.getCreatedAt());return m;}
 private Map<String,Object> riderView(RiderEntity r){return Map.of("id",r.getId(),"name",r.getName(),"status",r.getStatus(),"latitude",r.getLatitude(),"longitude",r.getLongitude(),"lastSeen",r.getLastSeen());}
 private Map<String,Object> offerView(OfferEntity o){return Map.of("offerId",o.getId(),"orderId",o.getOrderId(),"riderId",o.getRiderId(),"expiresAt",o.getExpiresAt(),"expired",o.isExpired(),"accepted",o.getAcceptedAt()!=null);}
 private void publish(OrderEntity o){
  if(org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive())
   org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
    new org.springframework.transaction.support.TransactionSynchronization(){@Override public void afterCommit(){send(o);}});
  else send(o);
 }
 private void send(OrderEntity o){for(SseEmitter e:streams.getOrDefault(o.getId(),new CopyOnWriteArrayList<>()))try{e.send(SseEmitter.event().name("order-update").data(view(o)));}catch(Exception ex){e.completeWithError(ex);}}
}
