# Architecture

```text
Client / Evaluator
      |
      v
Spring MVC REST Controllers
      |
      +--> JWT filter / Spring Security
      |
      +--> Order workflow ----> JPA ----> H2 or MySQL
      |          |
      |          +--> Rider dispatch / expiring offers
      |          +--> SSE order event streams
      |
      +--> HMAC payment webhook + event idempotency
      +--> Database-backed support response
```

## Data model
- Order: customer, restaurant, total, lifecycle status, assigned rider, timestamps.
- Rider: identity, availability, latest coordinates, last-seen time.
- Rider offer: order/rider pair, expiry, accepted timestamp.
- Idempotency record: request key -> created order.
- Payment event: unique provider event ID -> order and result.

## Tradeoffs
H2 is the zero-setup local default; MySQL can be selected with environment variables. JPA provides durable records. SSE is used for one-way order updates. The dispatch implementation is intentionally simple and should be upgraded with restaurant coordinates, Redis GEO/PostGIS for production scale (assignment already uses pessimistic row locks).
