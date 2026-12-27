package com.tomato.live;
import com.fasterxml.jackson.annotation.*;
import com.fasterxml.jackson.databind.*;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

@RestController
@RequestMapping("/api")
class ApiController {
 private final OrderRepository orders; private final RiderRepository riders; private final OfferRepository offers;
 private final IdempotencyRepository keys; private final PaymentEventRepository payments; private final ActorRepository actors;
 private final JwtService jwt; private final Dispatcher dispatcher; private final Tracker tracker; private final ObjectMapper json;
 @Value("${app.payment.webhook-secret}") private String webhookSecret;
 @Value("${app.eval.enabled}") private boolean evalEnabled;
 ApiController(OrderRepository orders,RiderRepository riders,OfferRepository offers,IdempotencyRepository keys,
   PaymentEventRepository payments,ActorRepository actors,JwtService jwt,Dispatcher dispatcher,Tracker tracker,ObjectMapper json){
  this.orders=orders;this.riders=riders;this.offers=offers;this.keys=keys;this.payments=payments;this.actors=actors;
  this.jwt=jwt;this.dispatcher=dispatcher;this.tracker=tracker;this.json=json;
 }
 record TokenRequest(@NotBlank String username,@NotBlank String role){}
 record CreateOrder(String customerId,@NotBlank String restaurantId,@NotNull @DecimalMin("0.01") BigDecimal total){}
 record StatusRequest(@NotNull OrderStatus status){}
 record Near(double lat,double lng){}
 record ActorsRequest(@Min(0) @Max(1000) int riders,@Min(0) @Max(1000) int restaurants,@Min(0) @Max(1000) int customers,
   Near near,@JsonProperty("rider_capacity") Integer riderCapacity){}
 record LocationRequest(@JsonAlias("lat") @NotNull @DecimalMin("-90") @DecimalMax("90") Double latitude,
   @JsonAlias({"lng","lon"}) @NotNull @DecimalMin("-180") @DecimalMax("180") Double longitude){}
 record SupportRequest(@NotBlank String question,@NotBlank String orderId){}

 @PostMapping("/auth/token") Map<String,String> token(@Valid @RequestBody TokenRequest r){
  String role=r.role().toUpperCase();
  if(!Set.of("CUSTOMER","RESTAURANT","RIDER","ADMIN").contains(role))throw ApiException.bad("Unsupported role");
  return Map.of("accessToken",jwt.create(r.username(),role),"tokenType","Bearer");
 }

 @PostMapping("/eval/actors") @Transactional Map<String,Object> evalActors(@Valid @RequestBody ActorsRequest r){
  if(!evalEnabled)throw ApiException.notFound("Evaluation hooks are disabled");
  Near near=r.near()==null?new Near(22.0574,78.9382):r.near();
  int capacity=r.riderCapacity()==null?2:r.riderCapacity();
  List<Map<String,Object>> rs=new ArrayList<>(),ks=new ArrayList<>(),cs=new ArrayList<>();
  for(int i=0;i<r.riders();i++){
   String id="rider-"+UUID.randomUUID();
   RiderEntity rider=new RiderEntity(id,id); rider.capacity(capacity); rider.location(near.lat(),near.lng()); riders.save(rider);
   rs.add(Map.of("id",id,"token",jwt.create(id,"RIDER"),"capacity",capacity));
  }
  for(int i=0;i<r.restaurants();i++)ks.add(actor("restaurant","RESTAURANT",near));
  for(int i=0;i<r.customers();i++)cs.add(actor("customer","CUSTOMER",near));
  return Map.of("riders",rs,"restaurants",ks,"customers",cs);
 }
 private Map<String,Object> actor(String prefix,String role,Near n){
  String id=prefix+"-"+UUID.randomUUID(); actors.save(new ActorEntity(id,role,n.lat(),n.lng()));
  return Map.of("id",id,"token",jwt.create(id,role));
 }

 @PostMapping("/orders") @ResponseStatus(HttpStatus.CREATED) @Transactional
 Map<String,Object> create(@RequestHeader("Idempotency-Key") String key,@Valid @RequestBody CreateOrder r,Authentication me){
  if(key.isBlank()||key.length()>120)throw ApiException.bad("Invalid Idempotency-Key");
  String customer=is(me,"ADMIN")&&r.customerId()!=null?r.customerId():me.getName();
  String scoped=customer+":"+key;
  var old=keys.findById(scoped);
  if(old.isPresent())return view(order(old.get().getOrderId()));
  OrderEntity o=orders.save(new OrderEntity(customer,r.restaurantId(),r.total()));
  keys.save(new IdempotencyEntity(scoped,o.getId()));
  return view(o);
 }
 @GetMapping("/orders") List<Map<String,Object>> list(Authentication me){
  return orders.findAll().stream().filter(o->canSee(o,me)).map(this::view).toList();
 }
 @GetMapping("/orders/{id}") Map<String,Object> get(@PathVariable String id,Authentication me){return view(visible(order(id),me));}

 @PostMapping("/orders/{id}/status") @Transactional
 Map<String,Object> status(@PathVariable String id,@Valid @RequestBody StatusRequest r,Authentication me){
  OrderEntity o=locked(id); OrderStatus next=r.status(),now=o.getStatus();
  boolean kitchen=is(me,"RESTAURANT")&&o.getRestaurantId().equals(me.getName());
  boolean carrier=is(me,"RIDER")&&me.getName().equals(o.getAssignedRiderId());
  boolean allowed=is(me,"ADMIN")||switch(next){
   case ACCEPTED,READY->kitchen;
   case PICKED_UP,DELIVERED->carrier;
   case CANCELLED->kitchen||(o.getCustomerId().equals(me.getName())&&now==OrderStatus.PLACED);
   default->false;
  };
  if(!allowed)throw new ApiException(HttpStatus.FORBIDDEN,"Not allowed to set "+next+" on this order");
  boolean legal=switch(next){
   case ACCEPTED->now==OrderStatus.PLACED;
   case READY->now==OrderStatus.ACCEPTED;
   case PICKED_UP->now==OrderStatus.READY&&o.getAssignedRiderId()!=null;
   case DELIVERED->now==OrderStatus.PICKED_UP;
   case CANCELLED->now==OrderStatus.PLACED||now==OrderStatus.ACCEPTED||now==OrderStatus.READY;
   default->false;
  };
  if(!legal)throw ApiException.conflict("Illegal order transition: "+now+" -> "+next);
  if(next==OrderStatus.ACCEPTED&&!o.isPaid())throw ApiException.conflict("Payment has not succeeded yet");
  o.status(next); orders.save(o);
  if(next==OrderStatus.CANCELLED)closeOffers(id);
  tracker.publish(id,"status",view(o));
  return view(o);
 }

 @PostMapping("/riders/{id}/location") @Transactional
 Map<String,Object> location(@PathVariable String id,@Valid @RequestBody LocationRequest r,Authentication me){
  own(id,me);
  RiderEntity rider=riders.findForUpdate(id).orElseThrow(()->ApiException.notFound("Rider not found"));
  rider.location(r.latitude(),r.longitude()); rider.status(RiderStatus.AVAILABLE); riders.save(rider);
  for(OrderEntity o:orders.findByAssignedRiderIdAndStatusNotIn(id,Dispatcher.CLOSED))tracker.publish(o.getId(),"location",view(o));
  return Map.of("id",id,"status",rider.getStatus(),"lat",rider.getLatitude(),"lng",rider.getLongitude());
 }
 @GetMapping("/riders/{id}/offers") Map<String,Object> riderOffers(@PathVariable String id,Authentication me){
  own(id,me);
  return Map.of("offers",offers.findByRiderId(id).stream().filter(Dispatcher::pending)
    .map(x->Map.of("offer_id",x.getId(),"order_id",x.getOrderId())).toList());
 }
 @PostMapping("/riders/{id}/offers/{offerId}/accept") @Transactional
 Map<String,Object> accept(@PathVariable String id,@PathVariable String offerId,Authentication me){
  own(id,me);
  OfferEntity first=offers.findById(offerId).orElseThrow(()->ApiException.notFound("Offer not found"));
  if(!first.getRiderId().equals(id))throw new ApiException(HttpStatus.FORBIDDEN,"Offer belongs to another rider");
  OrderEntity o=locked(first.getOrderId());
  RiderEntity rider=riders.findForUpdate(id).orElseThrow(()->ApiException.notFound("Rider not found"));
  if(o.getAssignedRiderId()!=null)throw ApiException.conflict("Order already assigned");
  if(o.getStatus()!=OrderStatus.READY)throw ApiException.conflict("Order is not ready");
  if(!Dispatcher.pending(first))throw ApiException.conflict("Offer expired");
  if(dispatcher.load(id)>=rider.getCapacity())throw ApiException.conflict("Rider is at capacity");
  first.accept(); offers.save(first); o.assign(id); orders.save(o);
  tracker.publish(o.getId(),"status",view(o));
  return Map.of("accepted",true,"order",view(o));
 }

 @GetMapping(value="/orders/{id}/track",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
 SseEmitter track(@PathVariable String id,Authentication me){return tracker.subscribe(id,view(visible(order(id),me)));}

 @PostMapping("/payments/webhook") @Transactional
 Map<String,Object> webhook(@RequestHeader(value="X-Signature",required=false) String header,@RequestBody String raw)throws Exception{
  Map<String,String> parts=new HashMap<>();
  if(header!=null)for(String p:header.split(",")){String[] kv=p.trim().split("=",2); if(kv.length==2)parts.put(kv[0],kv[1]);}
  String t=parts.getOrDefault("t",""),sig=parts.getOrDefault("v1","");
  if(!t.matches("\\d{1,12}")||!MessageDigest.isEqual(hmac(t+"."+raw).getBytes(StandardCharsets.UTF_8),sig.getBytes(StandardCharsets.UTF_8)))
   throw new ApiException(HttpStatus.UNAUTHORIZED,"Invalid webhook signature");
  if(Math.abs(Instant.now().getEpochSecond()-Long.parseLong(t))>300)
   throw new ApiException(HttpStatus.UNAUTHORIZED,"Stale webhook timestamp");
  JsonNode body=json.readTree(raw);
  String eventId=body.path("id").asText(""),orderId=body.path("data").path("order_id").asText("");
  if(eventId.isBlank()||orderId.isBlank()||!"payment.succeeded".equals(body.path("type").asText()))
   throw ApiException.bad("Unsupported webhook body");
  if(payments.existsById(eventId))return Map.of("received",true,"duplicate",true);
  OrderEntity o=locked(orderId);
  if(body.path("data").path("amount").decimalValue().compareTo(o.getTotal())!=0)throw ApiException.bad("Amount does not match order total");
  payments.save(new PaymentEventEntity(eventId,orderId,"SUCCEEDED"));
  o.pay(); orders.save(o);
  return Map.of("received",true,"duplicate",false);
 }

 /** Rule based support: every fact comes from a database lookup. No external LLM. */
 @PostMapping("/support/ask") Map<String,Object> support(@Valid @RequestBody SupportRequest r,Authentication me){
  OrderEntity o=visible(order(r.orderId()),me);
  String reason=switch(o.getStatus()){
   case PLACED->o.isPaid()?"AWAITING_RESTAURANT":"AWAITING_PAYMENT";
   case ACCEPTED->"RESTAURANT_PREPARING";
   case READY->o.getAssignedRiderId()==null?"NO_RIDER_YET":"RIDER_TO_PICK_UP";
   case PICKED_UP->"RIDER_ON_THE_WAY";
   case DELIVERED->"DELIVERED";
   case CANCELLED->"CANCELLED";
  };
  Integer eta=eta(o);
  String answer="Your order is "+o.getStatus()+" ("+reason.replace('_',' ').toLowerCase()+")."+(eta==null?"":" Estimated arrival in "+eta+" minutes.");
  return Map.of("answer",answer,"classification",reason,"orderId",o.getId(),"toolCalls",eta==null?List.of("get_order"):List.of("get_order","get_eta"));
 }

 /** Marks silent riders offline. */
 @Scheduled(fixedDelay=5000) @Transactional void offline(){
  for(RiderEntity r:riders.findAll())
   if(r.getStatus()!=RiderStatus.OFFLINE&&r.getLastSeen()!=null&&r.getLastSeen().isBefore(Instant.now().minusSeconds(60))){r.status(RiderStatus.OFFLINE);riders.save(r);}
 }
 /** Minutes at an assumed 20 km/h; null when coordinates are unknown. */
 private Integer eta(OrderEntity o){
  if(o.getAssignedRiderId()==null||Dispatcher.CLOSED.contains(o.getStatus()))return null;
  RiderEntity r=riders.findById(o.getAssignedRiderId()).orElse(null);
  ActorEntity to=actors.findById(o.getCustomerId()).orElse(null),from=actors.findById(o.getRestaurantId()).orElse(null);
  if(r==null||to==null)return null;
  double km;
  if(o.getStatus()==OrderStatus.PICKED_UP||from==null)km=Dispatcher.km(r.getLatitude(),r.getLongitude(),to.getLat(),to.getLng());
  else km=Dispatcher.km(r.getLatitude(),r.getLongitude(),from.getLat(),from.getLng())+Dispatcher.km(from.getLat(),from.getLng(),to.getLat(),to.getLng());
  return (int)Math.max(1,Math.ceil(km*3));
 }
 private Map<String,Object> view(OrderEntity o){
  Map<String,Object> m=new LinkedHashMap<>();
  m.put("id",o.getId());m.put("customerId",o.getCustomerId());m.put("restaurantId",o.getRestaurantId());m.put("total",o.getTotal());
  m.put("status",o.getStatus());m.put("paid",o.isPaid());m.put("assignedRiderId",o.getAssignedRiderId());m.put("createdAt",o.getCreatedAt());
  if(o.getAssignedRiderId()!=null)riders.findById(o.getAssignedRiderId()).ifPresent(r->m.put("riderLocation",Map.of("lat",r.getLatitude(),"lng",r.getLongitude())));
  m.put("etaMinutes",eta(o));
  return m;
 }
 private void closeOffers(String orderId){for(OfferEntity x:offers.findByOrderId(orderId))if(x.getAcceptedAt()==null){x.expire();offers.save(x);}}
 private boolean is(Authentication me,String role){return me.getAuthorities().stream().anyMatch(a->a.getAuthority().equals("ROLE_"+role));}
 private void own(String riderId,Authentication me){if(!is(me,"ADMIN")&&!me.getName().equals(riderId))throw new ApiException(HttpStatus.FORBIDDEN,"Not your rider account");}
 private boolean canSee(OrderEntity o,Authentication me){
  String n=me.getName();
  return is(me,"ADMIN")||n.equals(o.getCustomerId())||n.equals(o.getRestaurantId())||n.equals(o.getAssignedRiderId());
 }
 private OrderEntity visible(OrderEntity o,Authentication me){if(!canSee(o,me))throw new ApiException(HttpStatus.FORBIDDEN,"Not your order");return o;}
 private OrderEntity order(String id){return orders.findById(id).orElseThrow(()->ApiException.notFound("Order not found"));}
 private OrderEntity locked(String id){return orders.findForUpdate(id).orElseThrow(()->ApiException.notFound("Order not found"));}
 private String hmac(String data)throws Exception{
  Mac mac=Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
  return HexFormat.of().formatHex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
 }
}
