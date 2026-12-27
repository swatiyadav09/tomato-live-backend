# AI usage log

## How AI was used
- Scaffolding the project structure, drafting API/controller code and documentation.
- Claude was used to review the code and fix bugs: the missing PLACED -> ACCEPTED transition, rider status handling, offer expiry and re-dispatch, row locking for assignment, duplicate request handling, error codes, a missing import and a reserved column name.
- AI also drafted the integration tests and helped with Postman testing and Git commands.

## What I verified myself
- Ran the application locally on Java 17 with the H2 database.
- Tested in Postman: token, rider creation, order creation, ACCEPTED, READY, offer accept and DELIVERED.

## Not yet verified
- Integration tests have not been run.
- Payment webhook, order tracking (SSE) and support API have not been manually tested.

## Note
/api/support/ask reads order data from the database. No external AI API is connected.
