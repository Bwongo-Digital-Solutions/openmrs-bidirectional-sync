# OpenMRS Bidirectional Sync

An offline-first, peer-to-peer synchronization engine for independently operating OpenMRS sites. Each facility runs its own standalone engine; any site can publish and receive changes. There is no required central hub.

**Status: early foundation / not production-ready.** This repository establishes the standalone service, MySQL persistence schema, authenticated APIs, event envelope, peer registry and deployment baseline. It is not yet a complete clinical synchronization system: production use requires tested source connectors, resource-specific destination adapters, bootstrap/reconciliation and clinical workflow validation.

## Product architecture

**The Standalone Sync Engine is the synchronization product. An OpenMRS OMOD is an optional integration connector, not a runtime dependency.**

The engine owns synchronization state and behavior: event normalization, durable queues, peer management, routing, deduplication, delivery retries, checkpoints, conflict handling, observability and synchronization policy. It runs independently of the OpenMRS application lifecycle and owns a dedicated MySQL database.

OpenMRS connectivity is provided through pluggable connectors:

- **Optional OpenMRS OMOD connector:** uses OpenMRS application events for semantic change notification and OpenMRS services for safe inbound application.
- **Connectorless CDC connector:** can observe committed MySQL changes (for example, through Debezium) when an OMOD cannot be installed. CDC is a change signal, not a clinical resource format; the engine must resolve changes into canonical resources.
- **REST/FHIR connector:** reads and applies resources through supported OpenMRS APIs. It can support polling/reconciliation and inbound writes without an OMOD. Change-feed completeness and polling costs must be evaluated for the installed modules.

The engine must never write directly to OpenMRS clinical tables. CDC may read the database change stream, but clinical writes must use supported OpenMRS services or REST/FHIR APIs.

```text
       OpenMRS Facility A                         OpenMRS Facility B
  ┌─────────────────────────┐                ┌─────────────────────────┐
  │ Optional OMOD / CDC /   │                │ Optional OMOD / CDC /   │
  │ REST-FHIR connector     │                │ REST-FHIR connector     │
  └────────────┬────────────┘                └────────────▲────────────┘
               │ events / resources                        │ apply resources
               ▼                                           │
  ┌─────────────────────────┐       HTTPS       ┌─────────────────────────┐
  │   Standalone Sync A     │◄─────────────────►│   Standalone Sync B     │
  │ queues, peers, routing, │                    │ queues, peers, routing, │
  │ dedupe, retries,        │                    │ dedupe, retries,        │
  │ conflicts, checkpoints │                    │ conflicts, checkpoints │
  └────────────┬────────────┘                    └────────────┬────────────┘
               │                                             │
          MySQL A                                        MySQL B
```

Each site can operate independently during network outages. Events are durably queued and delivered when connectivity returns.
Every installation must use its own unique, stable `SYNC_SITE_ID`; the `site-a` value in `.env.example` is only a placeholder. A site may register any number of peers, and peers may relay Bundles across a multi-site network.

## Foundation in this repository

- Java 17 / Spring Boot service.
- MySQL 8.4 persistence, Hibernate/JPA entities and Spring Data repositories for peers, outbox, delivery, inbox, conflicts and checkpoints; Flyway owns versioned schema migrations. Hibernate runs with `ddl-auto: validate`.
- MySQL 8.4 integration test that starts the real migration and validates Hibernate mappings against the migrated schema.
- JDBC for transactional queue operations and optimized SQL queries; JPA repositories for peer persistence and core table mappings.
- Authenticated APIs for peer registration and event submission/receipt.
- Event UUID idempotency and basic origin/visited-site loop protection.
- Scheduled outbound peer delivery worker with durable claims, peer Bearer authentication, retry backoff, dead-letter status and crash recovery.
- Conservative conflict records; no silent last-write-wins.
- Docker Compose and Maven CI.

## OpenMRS integration strategy

- For OpenMRS Core 2.9+, prefer typed Spring service lifecycle events through an optional thin OMOD connector. Use Core transactional outbox support only after verifying the exact Core patch level and module-listener behavior in integration tests.
- CDC is an optional connectorless change-capture path or completeness backstop for demonstrated gaps such as direct SQL writes. It requires binlog configuration, durable offsets and table filtering. Row-level events must be resolved into canonical OpenMRS resources.
- For older OpenMRS versions, an optional Atomfeed polling connector can retrieve changed resources through REST/FHIR APIs. Verify feed coverage for installed modules.
- REST/FHIR is the supported resource read/write boundary. Do not write directly to OpenMRS clinical tables.
- All source connectors submit the same normalized event contract to the standalone engine. The event protocol must not encode an assumption that the source is an OMOD.

## Integration work still required

- [x] Initial connector-neutral event ingestion route: `POST /api/v1/connectors/{connectorId}/events`.
- [x] Durable connector registry, independent connector credentials (PBKDF2 token hashes), connector health and source checkpoints; checkpoint updates share the event-acceptance transaction.
- [x] First optional OpenMRS Atomfeed polling connector: reads feed entries, fetches REST `v=full` resources, normalizes UPSERT events and uses the connector registry's durable cursor.
- [ ] OpenMRS Core 2.9 OMOD connector (optional) and CDC connector (optional).
- [x] Initial optional OpenMRS REST destination adapter with a limited resource allowlist and durable inbox retries. DELETE/VOID are rejected.\n- [ ] Cross-site resource identity mapping and reference resolution; do not enable REST apply for live clinical data until this is implemented and validated. The REST create API does not document a client-supplied UUID preservation guarantee.\n- [ ] Broader REST/FHIR resource resolver and resource-specific validation, provenance and resource-specific merge adapters.
- [ ] Full bootstrap/reconciliation, dependency ordering and checkpoints.
- [ ] Patient identity matching, UUID mapping, tombstones/void semantics and resource-specific merge policies.
- [ ] Token rotation, mTLS/OAuth options, rate limits and independent security review.
- [x] Audited dead-letter replay endpoint for inbox events (`POST /api/v1/inbox/{eventId}/replay`) with MySQL lifecycle coverage.\n- [ ] Operator-authorized outbound delivery replay endpoint (`POST /api/v1/outbox/{eventId}/deliveries/{peerSiteId}/replay`) with a durable replay audit trail; integration-test and two-site staging verification pending.
- [x] Two-agent MySQL end-to-end test with independent MySQL databases and synthetic bidirectional events.\n- [ ] End-to-end validation against the exact ClinicHIS/OpenMRS Core and REST Web Services module versions.
- [x] Initial operations dashboard, shell scripts and operational runbooks.\n- [ ] Production-grade monitoring, alerting and security review.

Do not deploy with sample credentials or expose the management API to the public internet.

## Peer onboarding and historical catch-up

Peer registration is future-only by default. Historical outbox delivery requires an explicit, bounded, audited operator request. See [Peer Onboarding and Historical Catch-up](docs/PEER_ONBOARDING_AND_HISTORICAL_CATCHUP.md) for the API, paging rules, status meanings and safe staging procedure.

## Interactive OpenMRS FHIR credential setup

Use `./scripts/configure-openmrs-fhir.sh` on each OpenMRS host to create a dedicated read-only OpenMRS service account and role through the REST API (or validate an existing account), test access from the sync-agent network, and safely save credentials to the local `.env`. The shell entry point invokes the Python provisioning helper and keeps FHIR polling and REST apply disabled. See [Interactive FHIR service-account setup](docs/INTERACTIVE_FHIR_SETUP.md).

Configure comma-separated resource types with `SYNC_OPENMRS_FHIR_RESOURCES` (currently limited to `Patient,Encounter,Observation` for scoped extraction). **Before enabling polling, configure `SYNC_OPENMRS_FHIR_PATIENT_UUIDS` with one or more explicit source OpenMRS Patient UUIDs.** The value is a comma-separated allowlist, limited to 100 UUIDs. An empty or malformed allowlist fails closed; there is no unrestricted extraction mode. Patient searches use `_id`; Encounter and Observation searches use the FHIR `patient` search parameter, and returned resources are independently checked against the allowlisted patient reference before enqueue. Each resource type retains its own durable checkpoint, which advances only after all configured patient searches and pagination chains complete successfully. Use synthetic patient UUIDs only in staging. This allowlist is a source-extraction scope control, not a substitute for destination identity mapping, reference rewriting, authorization or a full clinical safety review.


### Optional raw FHIR searchset Bundle transport

Raw Bundle transport is an independent, experimental path alongside the existing individual-resource event pipeline. It is disabled by default. Set `SYNC_OPENMRS_FHIR_BUNDLE_TRANSFER_ENABLED=true` on every participating source, receiving and relay site after the FHIR source connector has been configured and tested. When the setting is false, a site neither accepts inbound Bundles nor claims outbound Bundle deliveries. It does not enable REST destination apply.

When enabled, each FHIR search pagination response is stored as its own opaque Bundle page. The connector reads the HTTP response as bytes, parses a separate copy for validation, and persists the untouched response bytes in a `LONGBLOB` with a SHA-256 checksum. A page is deduplicated by its origin, connector, resource type, patient scope and payload checksum. The resource checkpoint advances only after every configured patient scope and all of its pages have been durably stored.

The receiver is `POST /api/v1/peers/{senderSiteId}/bundles`. It authenticates the **immediate sender** using that peer's Bearer token, verifies the checksum and searchset Bundle type, and stores the original bytes without applying clinical resources. The original `originSiteId` remains separate from the authenticated sender. Routing metadata carries the visited-site list; a receiving site adds itself before forwarding and excludes visited peers, preventing routing loops in multi-peer networks.

The request body is the original FHIR JSON bytes, not a JSON wrapper. Transport metadata is carried in these headers: `X-Sync-Bundle-Id`, `X-Sync-Origin-Site-Id`, `X-Sync-Connector-Id`, `X-Sync-Resource-Type`, `X-Sync-Patient-UUID`, `X-Sync-Page-Sequence`, `X-Sync-Visited-Sites` (comma-separated site IDs), and `X-Content-SHA256`. A searchset Bundle is treated as an opaque transport document; it is never submitted to OpenMRS as a FHIR transaction Bundle and is never applied by this feature.

## Optional OpenMRS Atomfeed source connector

The standalone engine can optionally poll an OpenMRS Atomfeed feed and fetch each entry's linked REST resource (`v=full`). It sends normalized `UPSERT` events into its own durable outbox; it does not install an OMOD, connect to the OpenMRS database, or apply inbound clinical data.

1. Register a connector using the admin API with connector ID `openmrs-atomfeed` and type `ATOMFEED`.
2. Save the one-time returned token as `OPENMRS_ATOMFEED_CONNECTOR_TOKEN`.
3. Set `OPENMRS_ATOMFEED_FEED_URL` to an Atomfeed endpoint, for example `https://openmrs.example.org/openmrs/ws/atomfeed/patient/recent`.
4. If OpenMRS requires HTTP Basic authentication, set `OPENMRS_ATOMFEED_USERNAME` and `OPENMRS_ATOMFEED_PASSWORD`.
5. Set `OPENMRS_ATOMFEED_ENABLED=true` and restart the sync agent.

The connector polls at `OPENMRS_ATOMFEED_POLL_INTERVAL_MS`, stores each accepted Atom entry ID as its source cursor, and follows `prev-archive` links (up to 25 pages) to locate the saved cursor. Resource links must resolve to the same origin as the configured feed URL.

Current scope is deliberately conservative: only entries with a stable ID and REST resource link are processed, as `UPSERT`. An unresolved entry stops the poll without advancing beyond it. Delete/void semantics, per-resource allowlists, full-history bootstrap and source-specific reconciliation remain future work. Test against a non-production OpenMRS instance before enabling at a live facility.

## Two-site staging deployment

A step-by-step guide for deploying a local/on-premises agent and a cloud agent, configuring VPN/TLS connectivity and peer credentials, and testing synthetic event delivery is available in [Two-site deployment and synchronization smoke test](docs/TWO_SITE_DEPLOYMENT.md). This is a staging guide only; it does not certify production readiness or safe live clinical synchronization.

## Operations dashboard and shell scripts

A lightweight authenticated dashboard is served at the engine root (`http://localhost:8090/`). It shows live peer health reachability, queue counters, recent inbox events and open conflicts, with animated connection indicators. The peer health check is an availability signal only; it does not confirm event delivery or clinical application. See [Operations](docs/OPERATIONS.md) for scripts to start, stop, restart, inspect logs, check health, register peers and manage connectors.

## Run

Requires Docker and Docker Compose.

```bash
cp .env.example .env
# Edit .env and set strong unique secrets before starting.
docker compose up --build
```

The Compose stack starts a dedicated MySQL 8.4 database and the sync engine. It does not reuse the OpenMRS database.

Health: `GET http://localhost:8090/actuator/health`

## API overview

Management API routes require `Authorization: Bearer $SYNC_ADMIN_TOKEN`. Incoming peer deliveries use the registered peer's shared Bearer token. Source connectors use individually generated credentials from the connector registry with the connector-neutral event endpoint. Register connectors through the admin API; the generated token is returned once and only its salted PBKDF2 hash is stored:

- `GET /api/v1/connectors` — list registered connectors and health/checkpoint metadata (never includes credentials).
- `POST /api/v1/connectors` — register a connector (`connectorId`, `connectorType`, `displayName`); returns a high-entropy bearer token once.
- `PATCH /api/v1/connectors/{connectorId}` — enable or disable a connector.
- `POST /api/v1/connectors/{connectorId}/events` — submit a normalized event using that connector's own bearer token. Optional `X-Source-Cursor` is committed atomically with newly accepted events; duplicates do not advance it.
- `POST /api/v1/adapters/openmrs/events` — legacy OpenMRS-specific route, retained for backward compatibility; continues to accept the configured legacy adapter credential (`SYNC_CONNECTOR_TOKEN`, falling back to `SYNC_ADAPTER_TOKEN`) without requiring a registry record.
- `GET /api/v1/site` — local site identity.
- `GET /api/v1/peers` and `POST /api/v1/peers` — peer management.
- `POST /api/v1/events` — enqueue an event using the administrative API.
- `POST /api/v1/peers/{siteId}/events` — receive an event from a peer.
- `GET /api/v1/inbox`, `GET /api/v1/conflicts`, `GET /api/v1/metrics/summary` — inspect synchronization state.
- `POST /api/v1/inbox/{eventId}/replay` — re-queue one `DEAD` inbox event after correcting the underlying issue. This endpoint requires the admin bearer token; it returns `202` when queued, `404` when the event does not exist and `409` when the event is not dead-lettered. Replay resets the retry counter for a new attempt cycle while retaining replay count and last replay timestamp.

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/PROTOCOL.md](docs/PROTOCOL.md), [docs/ROADMAP.md](docs/ROADMAP.md), and [docs/OPENMRS_ADAPTER.md](docs/OPENMRS_ADAPTER.md).

## Optional OpenMRS Docker network attachment

For deployments where OpenMRS runs in a separate Docker Compose project on the same host, see [Optional OpenMRS Docker network attachment](docs/OPENMRS_DOCKER_NETWORK.md). It uses a Compose overlay and the site-specific `OPENMRS_DOCKER_NETWORK` setting to attach only the sync agent to the existing OpenMRS network. Standalone deployments can continue using the base Compose file.
