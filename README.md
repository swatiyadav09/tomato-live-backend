# Tomato Live Backend

Spring Boot 3.4.5 / Java 17 backend starter implementing the core Tomato Live order-dispatch workflow.

## Run locally (no MySQL required)
1. Install JDK 17 and Maven 3.8+.
2. Open this folder in IntelliJ IDEA as a Maven project.
3. Run `mvn spring-boot:run` or run `TomatoLiveApplication`.
4. Health: http://localhost:8080/actuator/health
5. Swagger UI: http://localhost:8080/docs
6. H2 console: http://localhost:8080/h2-console (JDBC URL `jdbc:h2:file:./data/tomato_live`, user `sa`, blank password).

The default profile uses file-backed H2 so it starts without local MySQL. To use MySQL, set `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, and `DB_DRIVER` as described in `.env.example`.

## Authentication
Create a development token:
`POST /api/auth/token`
```json
{"username":"customer1","role":"CUSTOMER"}
```
Use the returned `accessToken` as `Authorization: Bearer <token>`.
Roles accepted: CUSTOMER, RESTAURANT, RIDER, ADMIN. This challenge demo issues tokens without password verification; replace with a real user store/password login before production.

## Main API examples

Create order (requires `Idempotency-Key`, bearer token):
`POST /api/orders`
```json
{"customerId":"C101","restaurantId":"R101","total":250.00}
```

List orders: `GET /api/orders`

Get order: `GET /api/orders/{orderId}`

Change state: `POST /api/orders/{orderId}/status`
```json
{"status":"ACCEPTED"}
```
Allowed transitions: PLACED -> ACCEPTED or CANCELLED; ACCEPTED -> READY or CANCELLED; READY -> PICKED_UP or CANCELLED; PICKED_UP -> DELIVERED. A READY transition creates rider offers.

Create evaluator rider: `POST /api/eval/actors`
```json
{"id":"R101","name":"Rider One"}
```
Update location: `POST /api/riders/R101/location`
```json
{"latitude":22.0574,"longitude":78.9382}
```
List offers: `GET /api/riders/R101/offers`
Accept offer: `POST /api/riders/R101/offers/{offerId}/accept`

Track order using Server-Sent Events: `GET /api/orders/{orderId}/track`

Payment webhook: `POST /api/payments/webhook`, header `X-Signature` is lowercase hex HMAC-SHA256 of the exact UTF-8 string `eventId:orderId:status`, using `PAYMENT_WEBHOOK_SECRET`. Example body:
```json
{"eventId":"evt-001","orderId":"ORDER_ID","status":"SUCCEEDED"}
```

Support: `POST /api/support/ask`
```json
{"question":"Where is my order?","orderId":"ORDER_ID"}
```
The response uses the persisted order status and does not invent tracking facts.

## Important implementation notes / limitations
- Orders, riders, offers, idempotency keys and webhook event IDs are persisted with JPA.
- Offer expiration is checked every 5 seconds; riders silent for 60 seconds are marked OFFLINE.
- Rider offers are ranked by approximate distance from (0,0) in this demo because restaurant coordinates are not part of the supplied API contract. Replace with restaurant coordinates / Redis GEO or PostGIS for real nearest-rider dispatch.
- JWT roles are embedded in tokens, role checks are optional (`ENFORCE_ROLES=true`); password-based account management still need production hardening.
- The payment webhook records successful events and is idempotent; payment state is not modelled as a separate order lifecycle gate.
- Offer assignment uses pessimistic row locks; high-contention concurrency tests are still pending.
- AI support endpoint is deterministic database-backed support, not an external LLM integration.
- This is a functional challenge implementation baseline, not a production-certified system. Run tests and validate against the exact evaluator contract before claiming full compliance.

## GitHub upload
Create a new empty GitHub repository, then from this folder:
```bash
git init
git add .
git commit -m "Build Tomato Live backend"
git branch -M main
git remote add origin https://github.com/YOUR_USERNAME/tomato-live-backend.git
git push -u origin main
```
Do not commit `.env`, database files, passwords or real secrets.
## Test logins
POST /api/auth/token with {"username":"admin","role":"ADMIN"}
Roles: CUSTOMER, RESTAURANT, RIDER, ADMIN (demo, no password)

## Feature status
Tested: token, rider, order creation, status flow, offer accept
Not tested: payment webhook, SSE tracking, support API

## AI usage log
See AI_USAGE.md
