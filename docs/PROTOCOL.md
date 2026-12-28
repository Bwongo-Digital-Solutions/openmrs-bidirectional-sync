# Event and transport protocol

An immutable event is identified by `eventId` (UUID). Required fields: `originSiteId`, `resourceType`, `resourceUuid`, `operation` (`UPSERT`, `DELETE`, `VOID`). `baseVersion` is a source-supplied revision when available. `payload` is a canonical API resource representation, never a database row. `visitedSites` records the forwarding path.

## Connector-neutral source ingestion

Any source connector submits the common event envelope to:

`POST /api/v1/connectors/{connectorId}/events`

For example, `connectorId` can be `openmrs-omod`, `debezium-mysql`, `atomfeed` or `rest-fhir`. The identifier is a lowercase slug matching `[a-z0-9][a-z0-9._-]{0,63}`.

Authentication: `Authorization: Bearer $SYNC_CONNECTOR_TOKEN`. The connector token is separate from the administrative and peer credentials. During migration, if `SYNC_CONNECTOR_TOKEN` is unset, the service accepts the legacy `SYNC_ADAPTER_TOKEN` on both the generic and legacy OpenMRS ingestion routes. Configure a unique high-entropy connector token per facility and use HTTPS.

The event's `originSiteId` must equal the receiving engine's configured `SYNC_SITE_ID`. A new event is durably enqueued and returns HTTP 202; a duplicate `eventId` returns HTTP 200 with `accepted: false`. The response echoes `connectorId` for request-level diagnostics. At this stage the connector ID is not yet persisted in a registry or on the outbox row; durable connector identity, per-connector credentials, health and checkpoints are follow-on work.

Example:

```http
POST /api/v1/connectors/debezium-mysql/events
Authorization: Bearer <SYNC_CONNECTOR_TOKEN>
Content-Type: application/json
```

```json
{
  "eventId": "b8eaa1c8-5b48-4c7d-8d8a-5b1849d8d34a",
  "originSiteId": "clinic-a",
  "resourceType": "Patient",
  "resourceUuid": "f7b3c5d1-9f3a-4e1a-8d0a-6c1e7f8a9b10",
  "operation": "UPSERT",
  "baseVersion": "optional-source-revision",
  "payload": { "resource": "canonical API representation" },
  "visitedSites": []
}
```

The legacy `POST /api/v1/adapters/openmrs/events` endpoint remains available and accepts the connector token, falling back to `SYNC_ADAPTER_TOKEN` when the new token is not configured.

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
