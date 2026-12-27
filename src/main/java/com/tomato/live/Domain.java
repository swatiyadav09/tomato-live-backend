package com.tomato.live;
import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

enum OrderStatus { PLACED, ACCEPTED, READY, PICKED_UP, DELIVERED, CANCELLED }
enum RiderStatus { AVAILABLE, BUSY, OFFLINE }

@Entity @Table(name="orders")
class OrderEntity {
 @Id private String id;
 private String customerId;
 private String restaurantId;
 @Column(precision=12, scale=2) private BigDecimal total;
 @Enumerated(EnumType.STRING) private OrderStatus status;
 private String assignedRiderId;
 private boolean paid;
 private Instant createdAt;
 private Instant updatedAt;
 protected OrderEntity() {}
 OrderEntity(String customerId,String restaurantId,BigDecimal total) {
  this.id=UUID.randomUUID().toString(); this.customerId=customerId; this.restaurantId=restaurantId;
  this.total=total; this.status=OrderStatus.PLACED; this.createdAt=Instant.now(); this.updatedAt=this.createdAt;
 }
 void pay(){paid=true;updatedAt=Instant.now();} public boolean isPaid(){return paid;}
 void status(OrderStatus s){this.status=s;this.updatedAt=Instant.now();}
 void assign(String riderId){this.assignedRiderId=riderId;this.updatedAt=Instant.now();}
 public String getId(){return id;} public String getCustomerId(){return customerId;}
 public String getRestaurantId(){return restaurantId;} public BigDecimal getTotal(){return total;}
 public OrderStatus getStatus(){return status;} public String getAssignedRiderId(){return assignedRiderId;}
 public Instant getCreatedAt(){return createdAt;} public Instant getUpdatedAt(){return updatedAt;}
}
@Entity @Table(name="riders")
class RiderEntity {
 @Id private String id; private String name;
 @Enumerated(EnumType.STRING) private RiderStatus status=RiderStatus.AVAILABLE;
 private double latitude; private double longitude; private Instant lastSeen;
 private int capacity=2;
 public int getCapacity(){return capacity;} void capacity(int c){capacity=c;}
 protected RiderEntity(){}
 RiderEntity(String id,String name){this.id=id;this.name=name;this.lastSeen=Instant.now();}
 void location(double lat,double lon){latitude=lat;longitude=lon;lastSeen=Instant.now();}
 void status(RiderStatus s){status=s;}
 public String getId(){return id;} public String getName(){return name;}
 public RiderStatus getStatus(){return status;} public double getLatitude(){return latitude;}
 public double getLongitude(){return longitude;} public Instant getLastSeen(){return lastSeen;}
}
@Entity @Table(name="rider_offers", uniqueConstraints=@UniqueConstraint(columnNames={"orderId","riderId"}))
class OfferEntity {
 @Id private String id; private String orderId; private String riderId; private Instant expiresAt;
 private Instant acceptedAt; private boolean expired;
 protected OfferEntity(){}
 OfferEntity(String orderId,String riderId,Instant expiresAt){this.id=UUID.randomUUID().toString();this.orderId=orderId;this.riderId=riderId;this.expiresAt=expiresAt;}
 public String getId(){return id;} public String getOrderId(){return orderId;} public String getRiderId(){return riderId;}
 public Instant getExpiresAt(){return expiresAt;} public Instant getAcceptedAt(){return acceptedAt;}
 public boolean isExpired(){return expired;} void accept(){acceptedAt=Instant.now();}
 void expire(){expired=true;}
 void renew(Instant until){expiresAt=until;expired=false;}
}
@Entity @Table(name="idempotency_records")
class IdempotencyEntity implements org.springframework.data.domain.Persistable<String> {
 @Override public String getId(){return key;}
 @Override public boolean isNew(){return true;}
 @Id @Column(name="idem_key") private String key; private String orderId;
 protected IdempotencyEntity(){}
 IdempotencyEntity(String key,String orderId){this.key=key;this.orderId=orderId;}
 public String getKey(){return key;} public String getOrderId(){return orderId;}
}
@Entity @Table(name="payment_events")
class PaymentEventEntity implements org.springframework.data.domain.Persistable<String> {
 @Override public String getId(){return eventId;}
 @Override public boolean isNew(){return true;}
 @Id private String eventId; private String orderId; private String result; private Instant receivedAt;
 protected PaymentEventEntity(){}
 PaymentEventEntity(String eventId,String orderId,String result){this.eventId=eventId;this.orderId=orderId;this.result=result;this.receivedAt=Instant.now();}
}

@Entity @Table(name="actors")
class ActorEntity {
 @Id private String id; @Column(name="actor_role") private String role; private double lat; private double lng;
 protected ActorEntity(){}
 ActorEntity(String id,String role,double lat,double lng){this.id=id;this.role=role;this.lat=lat;this.lng=lng;}
 public double getLat(){return lat;} public double getLng(){return lng;}
}
