# Event and transport protocol

An immutable event is identified by `eventId` (UUID). Required fields: `originSiteId`, `resourceType`, `resourceUuid`, `operation` (`UPSERT`, `DELETE`, `VOID`). `baseVersion` is an adapter-supplied revision when available. `payload` is an API resource representation, never a database row. `visitedSites` records the forwarding path.

## Outbound delivery

The local adapter submits an event to `POST /api/v1/events`. The agent writes it to the outbox and creates one durable delivery row per enabled peer. A scheduled worker claims due rows with MySQL `FOR UPDATE SKIP LOCKED`, sends the event to the peer's `POST /api/v1/peers/{originSiteId}/events` endpoint, and records the result.

- Successful HTTP responses mark that peer delivery as `DELIVERED`.
- Network errors and non-success HTTP responses are retried with exponential backoff, capped at one hour.
- A delivery becomes `DEAD` after the configured `SYNC_MAX_ATTEMPTS` limit.
- Events with no enabled peers are marked delivered because there is no remote delivery target.
- Claims left in `SENDING` after a worker crash are made eligible again after ten minutes.
- The receiver deduplicates by `eventId`; a repeated event acknowledgement is safe.

The sender authenticates using the peer's configured shared token in an HTTP Bearer header. Both sites must register each other using the same secret value. The receiving site verifies the token against the enabled peer record whose site ID matches `originSiteId`. Administrative routes continue to use `SYNC_ADMIN_TOKEN`.

## Receiving and applying events

The receiver persists the event before acknowledging it. This prototype stores incoming events in the inbox but does not yet apply them to OpenMRS. A resource adapter must validate, check versions, preserve audit attribution and apply through supported OpenMRS APIs.

Conflict detection is currently heuristic: a remote event is flagged if this site recently emitted a local event for the same resource. It is not vector-clock or field-level conflict resolution. All such records require manual review.

For production, configure HTTPS between agents, use unique high-entropy secrets, rotate shared tokens deliberately, and restrict peer network access. Delivery acknowledgement confirms durable receipt only; it does not mean the clinical resource has been applied.
