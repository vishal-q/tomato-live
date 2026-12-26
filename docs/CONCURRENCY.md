# Concurrency Safety & Race-Condition Prevention (Phase 9)

Tomato Live enforces assignment and capacity invariants **inside Turso (libSQL) transactions and database constraints** — never via application-level `if` checks alone.

## Race Conditions & Exact Defenses

| Scenario | Database / Transaction Guarantee |
| --- | --- |
| **Two dispatch workers try to assign the same order** | Partial unique index `uq_dispatch_offers_pending_order` on `dispatch_offers (order_id) WHERE status = 'PENDING'` + `BEGIN IMMEDIATE` write lock checking existing `PENDING` offer and `assigned_rider_id IS NULL`. Only one insert commits. |
| **Two orders compete for a rider's last capacity slot** | Atomic conditional update `UPDATE riders SET active_orders = active_orders + 1, version = version + 1 WHERE id = ? AND status = 'AVAILABLE' AND active_orders < max_capacity AND version = ?` plus table constraint `CHECK (active_orders <= max_capacity)`. Zero rows affected triggers full transaction rollback. |
| **Multiple riders accept the same order simultaneously** | Conditional update on `orders` requiring `assigned_rider_id IS NULL` and eligible status inside `BEGIN IMMEDIATE`, plus `affectedRowCount() == 1` check. Losers roll back and receive `ALREADY_ASSIGNED` (`409`). |
| **Rider accepts an expired offer (>30s)** | Conditional update checks `status = 'PENDING' AND expires_at > ?` inside the write transaction. Late acceptances always return `EXPIRED` (`409`), even if the background expiry sweep has not yet run. |
| **Rider goes OFFLINE during dispatch** | `DispatchConsumerWorker` re-reads authoritative rider status from Turso; `acceptOffer` re-checks `status IN ('AVAILABLE', 'BUSY')` inside the transaction before committing assignment. |
| **Duplicate `READY` events / RabbitMQ redelivery** | `hasActivePendingOffer` short-circuits duplicate messages; partial unique index blocks concurrent duplicate inserts; repeated `acceptOffer` by the winning rider returns an idempotent replay. |
| **Worker crashes after order becomes `READY`** | Transactional outbox row (`dispatch_events`, `status = 'PENDING'`) is committed in the same transaction as the order status change. `DispatchOutboxRelayScheduler` retries pending rows on startup/schedule up to `max-outbox-attempts` before marking `FAILED`. |
| **Stale Redis GEO entry** | Redis GEO only suggests candidate riders. `DispatchConsumerWorker` filters by heartbeat ZSET freshness (`<= 60s`) and always validates authoritative status/capacity in Turso before creating an offer. |

## Related Automated Tests

- `backend/src/test/java/com/tomatolive/dispatch/DispatchRaceConditionTest.java`
- `backend/src/test/java/com/tomatolive/dispatch/HundredConcurrentAcceptRaceTest.java`
- `backend/src/test/java/com/tomatolive/dispatch/Phase5DispatchEngineTest.java`
- `backend/src/test/java/com/tomatolive/dispatch/Phase9ConcurrencyReliabilityTest.java`
