# OpenMRS adapter contract and change-capture strategy

## Boundary

The sync agent runs as a separate service with its own MySQL database. An OpenMRS-side adapter is responsible for detecting changes and reading the canonical resource through supported OpenMRS APIs. It sends a normalized event to the local agent. The agent never writes directly to OpenMRS clinical tables.

## Ingestion endpoint

`POST /api/v1/adapters/openmrs/events`

Authentication: `Authorization: Bearer $SYNC_ADAPTER_TOKEN`

The adapter token is separate from the administrative token and peer shared tokens. Configure a unique, high-entropy value for each local installation.

The request body is the common `SyncEvent` envelope:

```json
{
  "eventId": "b8eaa1c8-5b48-4c7d-8d8a-5b1849d8d34a",
  "originSiteId": "clinic-a",
  "resourceType": "Patient",
  "resourceUuid": "f7b3c5d1-9f3a-4e1a-8d0a-6c1e7f8a9b10",
  "operation": "UPSERT",
  "baseVersion": "optional-source-revision",
  "payload": {
    "resource": "normalized OpenMRS REST or FHIR representation"
  },
  "visitedSites": []
}
```

The adapter must generate a stable UUID for each source change, not merely reuse the resource UUID. Feed entry IDs or CDC offsets can be used as inputs to a deterministic UUID function. Re-delivery of the same source change must produce the same event UUID. A later update to the same patient must produce a different event UUID.

The adapter must only submit events whose `originSiteId` equals the local agent's configured `SYNC_SITE_ID`. The payload must be a supported resource representation, not a raw database row. Do not include passwords, authentication tokens or unrelated sensitive fields.

## Preferred change-capture options

### OpenMRS Core 2.9+

OpenMRS Core 2.9.x provides a Spring application-event framework with typed service lifecycle events for operations such as save, void, unvoid, retire, unretire and purge. These events carry OpenMRS entities and are the preferred starting point for semantic synchronization. Where supported and verified on the exact Core patch level, `OutboxableEvent` plus `@OutboxEventListener` can persist events in the source transaction and deliver them asynchronously. Test module-defined listeners against the exact deployed Core build before depending on this path; event/outbox behavior has had version-specific issues.

The separate OpenMRS Debezium publisher can emit `CDCEvent` instances for committed database changes, including writes that bypass service APIs. Treat this as an optional completeness backstop, not the default first implementation: CDC is row/table-oriented, requires MySQL binlog privileges and durable offset/history storage, and may emit framework-table noise unless tables are filtered. Its payloads must be mapped or refetched into OpenMRS resources before they become sync events.

Do not assume that an arbitrary external Debezium/Kafka deployment automatically produces OpenMRS `CDCEvent` objects. The OpenMRS publisher integration is a separate component that must be installed, configured and tested.

### Older OpenMRS versions

Provide an Atomfeed polling adapter where the Atomfeed module is supported and enabled. Treat the feed as a change notification, then retrieve the changed resource using the REST API (or FHIR2 where the resource is supported). Persist the feed cursor only after the normalized event is durably accepted by the local agent.

Atomfeed publishing coverage depends on the modules and version in the implementation. Verify patient, encounter, observation, order, void and delete behavior before relying on it as a complete change log.

## Common normalization rules

- Prefer typed service lifecycle events for normal OpenMRS 2.9+ writes. Add CDC only for demonstrated coverage gaps (e.g. raw SQL or cascades) and reconcile periodically.
- Map OpenMRS resource classes to stable resource types such as `Patient`, `Encounter`, `Observation`, `Visit`, `Order` and `Location`.
- Map create/update to `UPSERT`; preserve void and delete as distinct operations (`VOID` and `DELETE`).
- Preserve the OpenMRS UUID as the resource identity. Never use numeric database IDs as cross-site identifiers.
- Include a source revision or version when one is reliably available.
- Use a stable event UUID derived from the source event identity/offset.
- Fetch the resource via OpenMRS REST/FHIR after notification, rather than reconstructing clinical objects from table-level CDC rows in the agent.
- Maintain a durable source checkpoint. Advance it only after the agent acknowledges durable outbox acceptance.
- Handle retries and duplicate notifications idempotently.

## Current implementation status

The sync agent now exposes the authenticated normalized-event ingestion endpoint. The actual OpenMRS OMOD listener, CDC publisher compatibility verification, Atomfeed poller and resource apply adapter remain future implementation work. No clinical write-back is performed by this endpoint.
