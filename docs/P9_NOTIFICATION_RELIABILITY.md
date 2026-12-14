# Notification reliability and reconciliation

Notification delivery is at least once. Clients deduplicate by event ID and reconcile
through the event's REST path. Cross-instance realtime routing remains deferred.

## Durable delivery

Broker publication requires a publisher confirmation. Consumer failures preserve the
outbox record and its existing bounded retry budget and next eligible time. Duplicate
messages cannot bypass a delayed or exhausted retry. Notification insertion remains
idempotent through the existing event/recipient/channel unique index. Provider delivery
is marked SENT only after a valid receipt; failed provider attempts retain the existing
five-attempt, thirty-second retry policy. Broker and consumer budgets are unchanged.

Realtime hints publish only after the consuming transaction commits. An outbox rollback
therefore cannot expose an uncommitted lifecycle event. Losing a hint does not acknowledge
a push: the durable notification and REST state remain authoritative. Provider success
followed by a local transaction failure can cause repeat external delivery; this design
does not promise exactly-once delivery.

## Authorization and transaction order

Delivery acquires recipient identity locks before the booking lock, then rechecks the
outbox/notification state and generation. Identity validation, booking serialization and
the provider call occur within the delivery transaction. Concurrent cancellation or
reassignment either commits first and invalidates delivery, or waits for the authorized
delivery to finish before committing. This cannot retract an already accepted provider
message from a device. Booking locks are never followed by new Helper identity locks.

This preserves P8's dedicated FOR NO KEY UPDATE service-start authorization path and
its original controlled race assertions. Notification identity locks do not change
authorization behavior of unrelated actor callers.

Recipient authorization and event relevance are separate checks. Obsolete state hints
are suppressed without disconnecting a valid socket. A current assignment event cannot
authorize a former Helper. Historical assignment-cancelled events require a matching
cancelled assignment generation and an active approved Helper. Their reconcile path is
`/api/v1/helpers/me/job-requests`; it grants no access to the replacement Helper,
Customer details, booking commands or OTPs. Existing booking ownership checks remain.

Offer withdrawal and its generation-tagged outbox insertion use one set-based SQL
statement in the caller's transaction. Rollback restores both. Repeated withdrawal
does not create duplicate events and acceptance excludes the winning Helper.

## Compatibility and verification

No migration is added. V1 through V15, lifecycle defaults, CI, scripts, Maven settings
and dependencies remain unchanged. Production lifecycle activation stays disabled.
Payment, settlement, billing, ledger, Mobile and Admin Web implementations are excluded.

The existing CI runs on ubuntu-latest with Temurin Java 21 and PowerShell. It provisions
PostgreSQL/PostGIS, Redis DB 15 and RabbitMQ, then invokes:

```powershell
./scripts/test-helper-mobile.ps1 -TestDatabaseUrl 'jdbc:postgresql://127.0.0.1:5432/dosth_helper_mobile_test_ci' -Clean -Verify -AllowDependencyDownload
```

Local verification uses the same runner and clean/verify phases against isolated test
databases on the existing services. Cached dependencies permit offline Maven execution.
UUID schemas, Redis prefixes and RabbitMQ test topology prevent fixture collisions.
Logs must remain outside target when clean executes. Local Windows results do not
establish Linux CI success, and the deployed backend API is not started locally.

The unchanged workflow triggers pushes only on main and feat/**. The requested fix/**
publication branch will receive CI through a later pull request targeting main, rather
than its branch push. No PR is automatically created by this work.
