# Event and transport protocol

An immutable event is identified by `eventId` (UUID). Required fields: `originSiteId`, `resourceType`, `resourceUuid`, `operation` (`UPSERT`, `DELETE`, `VOID`). `baseVersion` is a source-supplied revision when available. `payload` is a canonical API resource representation, never a database row. `visitedSites` records the forwarding path.

## Connector registry and source ingestion

Management operations require the admin bearer token:

- `POST /api/v1/connectors` registers a connector with `connectorId`, `connectorType` (`OPENMRS_OMOD`, `MYSQL_CDC`, `ATOMFEED`, `REST_FHIR`, or `CUSTOM`) and `displayName`.
- The response includes a randomly generated bearer token exactly once. The database stores a per-token random salt and PBKDF2-HMAC-SHA256 hash; raw credentials are never returned by list or status APIs. Store the token in the connector's secret manager.
- `GET /api/v1/connectors` lists connector status, last-seen/last-accepted timestamps, source cursor and accepted-event count, but no token material.
- `PATCH /api/v1/connectors/{connectorId}` enables or disables a connector. Disabled and unknown connectors cannot ingest.
- Connector IDs match `[a-z0-9][a-z0-9._-]{0,63}`.

Each connector submits the common event envelope to `POST /api/v1/connectors/{connectorId}/events` with its own `Authorization: Bearer <connector-token>`. The event's `originSiteId` must equal the local `SYNC_SITE_ID`. Optionally provide `X-Source-Cursor` (maximum 4096 characters) to record the source offset represented by the event.

Event insertion, last-accepted health update, and checkpoint advancement execute in one database transaction. A duplicate event ID does not advance the cursor. If persistence fails, the transaction rolls back and the connector must retry the event with the same event ID and cursor. Therefore, a connector must only submit a cursor that represents data included in that event/accepted batch; this API currently accepts one event per request.

The legacy `POST /api/v1/adapters/openmrs/events` route remains available with its prior configured token behavior and does not require a registry record, preserving existing OMOD deployments during migration. The generic route does not use the legacy shared token.

Example registration:

```http
POST /api/v1/connectors
Authorization: Bearer <SYNC_ADMIN_TOKEN>
Content-Type: application/json

{"connectorId":"debezium-mysql","connectorType":"MYSQL_CDC","displayName":"OpenMRS MySQL CDC"}
```

Example ingestion:

```http
POST /api/v1/connectors/debezium-mysql/events
Authorization: Bearer <one-time-issued-connector-token>
X-Source-Cursor: mysql-bin.000042:9182
Content-Type: application/json
```

## Outbound delivery

The local source connector submits an event to the connector-neutral route. The agent writes it to the outbox and creates one durable delivery row per enabled peer. A scheduled worker claims due rows with MySQL `FOR UPDATE SKIP LOCKED`, sends the event to the peer's `POST /api/v1/peers/{originSiteId}/events` endpoint, and records the result.

- Successful HTTP responses mark that peer delivery as `DELIVERED`.
- Network errors and non-success HTTP responses are retried with exponential backoff, capped at one hour.
- A delivery becomes `DEAD` after the configured `SYNC_MAX_ATTEMPTS` limit.
- Events with no enabled peers are marked delivered because there is no remote delivery target.
- Claims left in `SENDING` after a worker crash are made eligible again after ten minutes.
- The receiver deduplicates by `eventId`; a repeated event acknowledgement is safe.

The sender authenticates using the peer's configured shared Bearer token. Both sites must register each other using the same secret value. The receiving site verifies the token against the enabled peer record whose site ID matches `originSiteId`. Administrative routes continue to use `SYNC_ADMIN_TOKEN`.

## Receiving and applying events

The receiver persists the event before acknowledging it. This prototype stores incoming events in the inbox but does not yet apply them to OpenMRS. A resource adapter must validate, check versions, preserve audit attribution and apply through supported OpenMRS APIs.

Conflict detection is currently heuristic: a remote event is flagged if this site recently emitted a local event for the same resource. It is not vector-clock or field-level conflict resolution. All such records require manual review.

For production, configure HTTPS between agents, use unique high-entropy secrets, rotate shared tokens deliberately, and restrict peer network access. Delivery acknowledgement confirms durable receipt only; it does not mean the clinical resource has been applied.
