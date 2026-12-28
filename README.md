# OpenMRS Bidirectional Sync

An offline-first, peer-to-peer synchronization agent for independently operating OpenMRS sites. Each site runs its own agent; any site can publish and receive changes. There is no required central hub.

**Status: early foundation / not production-ready.** This repository establishes the service, MySQL persistence schema, authenticated API, event envelope, peer registry and deployment baseline. It is not yet a complete OpenMRS integration: production use requires tested change-capture and resource-specific apply adapters, plus clinical workflow validation.

## Recommended deployment architecture

Run this engine as a separate service beside each OpenMRS installation. Use a small OpenMRS module/adapter for change capture and application through supported OpenMRS APIs. The engine owns its own MySQL database and must not write directly to OpenMRS clinical tables.

This separation isolates sync queues and retries from the OpenMRS application lifecycle, permits independent upgrades, and supports peer-to-peer communication between facilities.

```text
OpenMRS A <-> OpenMRS adapter A <-> Sync agent A <----HTTPS----> Sync agent B <-> OpenMRS adapter B <-> OpenMRS B
                                           |                              |
                                      MySQL A                         MySQL B
```

## Foundation in this repository

- Java 17 / Spring Boot service.
- MySQL 8.4 persistence, Hibernate/JPA entities and Spring Data repositories for peers, outbox, delivery, inbox, conflicts and checkpoints; Flyway owns versioned schema migrations. Hibernate runs with `ddl-auto: validate`; it does not mutate production schemas.
- MySQL 8.4 integration test that starts the real migration and validates Hibernate mappings against the migrated schema (using a MySQL service in CI).
- JDBC remains in use for transactional queue operations and optimized SQL queries; JPA repositories currently cover peer persistence and map the core tables.
- Authenticated API for peer registration and event submission/receipt.
- Event UUID idempotency and basic origin/visited-site loop protection.
- Scheduled outbound peer delivery worker with durable claims, peer Bearer authentication, retry backoff, dead-letter status and crash recovery.
- Conservative conflict records; no silent last-write-wins.
- Docker Compose and Maven CI.

## OpenMRS event-source strategy

- For OpenMRS Core 2.9+, use typed Spring service lifecycle events as the primary application-level change source. Use the transactional outbox only after verifying the exact Core patch level and module-listener behavior in an integration test.
- Treat the OpenMRS Debezium publisher / CDCEvent path as an optional completeness backstop for direct SQL and other writes that bypass service APIs. It requires MySQL binlog configuration and table filtering, and its row-level events need careful mapping back to OpenMRS resources.
- For older OpenMRS versions, provide an Atomfeed polling adapter and retrieve changed resources through REST/FHIR APIs. Verify feed coverage for the installed modules; do not assume every clinical mutation is published.
- Do not deploy a separate Kafka Connect stack by default. Embedded CDC is an optional source adapter, not the sync transport or the destination write mechanism.
- All source adapters submit the same normalized SyncEvent envelope to `POST /api/v1/adapters/openmrs/events` using `SYNC_ADAPTER_TOKEN`.

## Integration work still required

- OpenMRS 2.9+ typed service-event adapter, optional CDC completeness adapter, legacy Atomfeed adapter, and resource-specific apply adapters.
- Full bootstrap/reconciliation, dependency ordering and checkpoints.
- Patient identity matching, UUID mapping, tombstones/void semantics and resource-specific merge policies.
- Token rotation workflow, mTLS/OAuth options, rate limits and independent security review.
- End-to-end tests against the exact ClinicHIS/OpenMRS module versions.
- Admin UI, monitoring dashboards and operational runbooks.

Do not deploy with sample credentials or expose the management API to the public internet.

## Run

Requires Docker and Docker Compose.

```bash
cp .env.example .env
# Edit .env and set strong unique secrets before starting.
docker compose up --build
```

The Compose stack starts a dedicated MySQL 8.4 database and the sync agent. Hibernate validates mapped entities against the Flyway-managed schema at startup. The service does not reuse the OpenMRS database.

Health: `GET http://localhost:8090/actuator/health`

## API overview

Management API routes require `Authorization: Bearer $SYNC_ADMIN_TOKEN`. Incoming peer deliveries use the registered peer's shared Bearer token. The local OpenMRS adapter uses the separate `Authorization: Bearer $SYNC_ADAPTER_TOKEN` credential.

- `GET /api/v1/site` — local site identity.
- `GET /api/v1/peers` — list registered peers (tokens are never returned).
- `POST /api/v1/peers` — register/update a peer.
- `POST /api/v1/events` — enqueue an event using the administrative API.
- `POST /api/v1/adapters/openmrs/events` — submit a normalized OpenMRS event using the adapter token.
- `POST /api/v1/peers/{siteId}/events` — receive an event from a peer (peer-specific shared-token authentication).
- `GET /api/v1/inbox` — inspect received event metadata.
- `GET /api/v1/conflicts` — inspect open conflicts.

See [docs/PROTOCOL.md](docs/PROTOCOL.md), [docs/ROADMAP.md](docs/ROADMAP.md), and [docs/OPERATIONS.md](docs/OPERATIONS.md).
