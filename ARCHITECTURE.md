# Architecture

```text
Client -> JWT filter -> ApiController -> JPA -> H2
                            |             ^
                     READY order          |
                            v             |
              sweep -> in-memory queue -> Dispatcher thread
ApiController -> Tracker (SSE: status, location, ETA)
Payment provider -> signed webhook -> order marked paid
```

## Assignment safety
One dispatcher thread creates one pending offer per order. Accept locks the order row, then the rider row, and rechecks expiry, assignment and capacity.

## Trade-offs and limits
- Rider locations are in H2 and nearest-rider search scans all riders; Redis GEO or PostGIS is the next step.
- The queue is in memory, rebuilt from READY orders every second.
- Single instance only. H2 data is lost when a free host restarts.
- ETA uses straight line distance at 20 km/h.
- Support answers are rule based database lookups, not an LLM.
- /api/auth/token is a demo login without passwords.
- No simulator or dispatch race tests yet.
