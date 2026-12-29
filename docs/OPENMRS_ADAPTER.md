# Optional OpenMRS connector contract

## Product boundary

The Standalone Sync Engine is the synchronization product. It owns the MySQL sync database, event protocol, peer registry, routing, durable queues, deduplication, retries, checkpoints, conflict coordination and operational APIs.

An OpenMRS OMOD is optional. It is a thin integration connector used when a facility wants semantic change notifications from OpenMRS Core and/or needs an in-process path to apply incoming changes through OpenMRS services. The engine must remain deployable without this OMOD.

The engine must never write directly to OpenMRS clinical tables. All inbound clinical writes must go through supported OpenMRS services or REST/FHIR APIs.

## Connector modes

### 1. Optional OpenMRS Core 2.9+ OMOD

- Subscribe to typed Core service lifecycle events.
- Convert supported changes into the common SyncEvent contract.
- Persist or hand off source event identity/checkpoint safely; do not perform network calls in a clinical transaction.
- Send normalized events to the local engine through `POST /api/v1/connectors/openmrs-omod/events`.
- Receive authorized apply instructions and use OpenMRS services for resource-specific writes.
- Suppress or mark changes caused by inbound synchronization so they are not re-originated as independent changes.

Use Core transactional outbox support only after verifying the exact Core patch level and module listener behavior in integration tests. The OMOD must not become the owner of peer routing, cross-site conflict policy, or distributed delivery queues.

### 2. Connectorless CDC

The standalone deployment may consume committed MySQL change streams (for example, using Debezium) without an OMOD. CDC is a source signal, not a canonical clinical resource payload. The connector must:
- Filter relevant OpenMRS tables and ignore framework noise.
- Persist offsets/checkpoints durably.
- Resolve row changes to canonical resources through supported OpenMRS APIs where possible.
- Handle transactions, cascades, voids and deletes carefully.
- Submit normalized events through `POST /api/v1/connectors/debezium-mysql/events`.
- Never apply inbound changes by writing database rows.

CDC requires binlog configuration and appropriate read privileges. It is optional and should be introduced only when its coverage benefit justifies operational complexity.

### 3. REST/FHIR connector

A connector can read and apply resources using supported OpenMRS REST or FHIR APIs. It can support polling, reconciliation and inbound writes without installing an OMOD. Change-feed coverage and polling intervals must be validated for the installed OpenMRS modules. Submit source events through `POST /api/v1/connectors/rest-fhir/events`.

## Connector-neutral ingestion contract

All connectors submit the same versioned SyncEvent envelope to:

`POST /api/v1/connectors/{connectorId}/events`

Authentication: `Authorization: Bearer $SYNC_CONNECTOR_TOKEN`. The route validates the connector ID slug, verifies the connector credential and requires `originSiteId` to match the local engine's `SYNC_SITE_ID`. The legacy `POST /api/v1/adapters/openmrs/events` route remains available during migration and accepts the new connector token or the legacy adapter token.

Example body:

```json
{
  "eventId": "b8eaa1c8-5b48-4c7d-8d8a-5b1849d8d34a",
  "originSiteId": "clinic-a",
  "resourceType": "Patient",
  "resourceUuid": "f7b3c5d1-9f3a-4e1a-8d0a-6c1e7f8a9b10",
  "operation": "UPSERT",
  "baseVersion": "optional-source-revision",
  "payload": { "resource": "canonical OpenMRS REST or FHIR representation" },
  "visitedSites": []
}
```

The current implementation uses one shared connector-ingestion token. It returns the connector ID in the response for diagnostics but does not yet persist a connector registry, per-connector credential, health state or checkpoint. Those are explicit next milestones, not current capabilities.

## Common connector rules

- Every connector identifies the local source site and connector instance.
- Every connector submits the same versioned SyncEvent envelope; transport/source-specific metadata belongs in connector metadata, not in the clinical resource payload.
- Preserve OpenMRS UUIDs as resource identities; never use numeric database IDs across facilities.
- Map create/update to `UPSERT`; preserve void and delete as distinct operations.
- Include a source revision when reliably available.
- Payloads must be supported resource representations, never raw database rows or serialized Hibernate entities.
- Exclude passwords, authentication tokens and unrelated sensitive fields.
- Advance source checkpoints only after the standalone engine durably accepts the event.
- Retry safely and make duplicate delivery idempotent.

## Current implementation status

The standalone engine now exposes a connector-neutral ingestion route alongside the backward-compatible OpenMRS-specific route. Both persist normalized events into the same durable outbox and use the existing peer delivery pipeline. It does not yet provide a connector registry/SPI, connector-specific credentials/checkpoints, an OMOD implementation, a CDC consumer, a complete REST/FHIR connector, or clinical write-back. Receiving a peer event currently confirms durable inbox storage; it does not mean the resource has been applied to OpenMRS.


## Standalone Atomfeed polling connector

The standalone engine includes an optional source connector. It polls an Atomfeed URL, reads entry IDs/categories/REST links, fetches canonical resource JSON through OpenMRS REST, and submits stable event IDs to the engine's connector registry and outbox. Configuration is documented in the README.

This engine-side integration does not require an OMOD. It currently emits UPSERT events only; inbound resource application and delete/void semantics are not implemented.


## Optional OpenMRS REST destination connector

The standalone engine can apply received inbox events through OpenMRS REST Web Services when `OPENMRS_REST_APPLY_ENABLED=true`. Configure the REST v1 base URL, a dedicated OpenMRS integration account, and a narrow `OPENMRS_REST_RESOURCE_ALLOWLIST`. The initial implementation supports Patient, Person, Encounter and Obs by default. Existing resources are updated using OpenMRS REST partial-update POST semantics; missing resources are created by POSTing to the collection endpoint. Clinical DELETE/VOID requests use REST DELETE without `purge=true`. Network requests are made outside inbox-claim transactions. Failed applies use durable exponential retries and become `DEAD` after the configured maximum attempts.

The adapter does not guarantee that arbitrary resources can be created: required references (concepts, encounter types, locations, providers, care settings, etc.) must already exist and be mapped at the destination. It does not yet implement a complete dependency graph, patient identity matching, cross-site UUID mapping, or resource-specific conflict merge policies. Keep it disabled until validated against the exact OpenMRS and REST module versions and a non-production dataset.


## Incremental OpenMRS FHIR R4 source connector (initial implementation)

The engine includes an optional FHIR R4 polling connector for Patient, Encounter and Observation. It reads the local OpenMRS FHIR2 endpoint and queues the returned FHIR resource representation as an UPSERT event. It does not write to OpenMRS and does not enable destination apply.

Configuration (disabled by default):

- `OPENMRS_FHIR_ENABLED=false`
- `OPENMRS_FHIR_CONNECTOR_ID=openmrs-fhir`
- `OPENMRS_FHIR_CONNECTOR_TOKEN` — token returned when registering this connector as type `REST_FHIR`
- `OPENMRS_FHIR_BASE_URL` — local endpoint ending in `/openmrs/ws/fhir2/R4`
- `OPENMRS_FHIR_USERNAME` and `OPENMRS_FHIR_PASSWORD` — dedicated read-only OpenMRS account
- `OPENMRS_FHIR_POLL_INTERVAL_MS=30000`
- `OPENMRS_FHIR_PAGE_SIZE=100`
- `OPENMRS_FHIR_INITIAL_LOOKBACK_DAYS=30`
- `OPENMRS_FHIR_OVERLAP_SECONDS=120`
- `OPENMRS_FHIR_SAFETY_LAG_SECONDS=30`

The migration creates independent durable watermarks for Patient, Encounter and Observation under the connector ID. Each resource type is polled independently. A watermark advances only after all pages have been fetched and all returned resource events have been durably enqueued. A failed page or invalid resource leaves that resource type's watermark unchanged. The next poll re-reads an overlap window; deterministic event IDs make re-enqueueing safe.

Pagination links are restricted to the configured FHIR endpoint origin and path. The connector enforces a page-count limit and rejects repeated next-page URLs. FHIR resources must include a logical `id` and `meta.lastUpdated`; `meta.versionId` is retained as the event base version when available.

Important limitations before staging:

- The connector has not yet been proven against both installed OpenMRS sites under long-running polling, interruption and restart.
- FHIR resource UUID preservation and reference resolution at the destination are not solved by extraction. Do not enable REST apply.
- This is an incremental extraction mechanism, not a deletion/void feed. Absence from a search result must never be interpreted as deletion.
- Use a dedicated read-only OpenMRS account and keep both source polling and destination apply disabled until the connector's CI and two-site staging checks pass.
