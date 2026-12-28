# OpenMRS Bidirectional Sync

An offline-first, peer-to-peer synchronization agent for independently operating OpenMRS sites. Each site runs its own agent; any site can publish and receive changes. There is no required central hub.

**Status: early foundation / not production-ready.** This repository establishes the service, persistence schema, authenticated API, event envelope, peer registry and deployment baseline. It is not yet a complete OpenMRS integration: production use requires a tested change-capture adapter and resource-specific apply adapter, plus clinical workflow validation.

## Architecture

```text
OpenMRS A -> capture adapter -> A outbox --HTTPS--> B inbox -> apply adapter -> OpenMRS B
OpenMRS A <- apply adapter <- A inbox <--HTTPS-- B outbox <- capture adapter <- OpenMRS B
```

The agent never writes directly to OpenMRS clinical database tables. Adapters must use supported OpenMRS APIs and preserve OpenMRS validation, audit and business rules.

## Foundation in this repository

- Java 17 / Spring Boot service.
- PostgreSQL persistence and Flyway schema for peers, durable outbox/inbox, deliveries, checkpoints and conflicts.
- Authenticated API for peer registration and event submission/receipt.
- Event UUID idempotency and basic origin/visited-site loop protection.
- Durable delivery queue schema (outbound peer transport/retry worker is not implemented yet).
- Conservative conflict records; no silent last-write-wins.
- Docker Compose and Maven CI.

## Integration work still required

- OpenMRS Atomfeed/REST/FHIR2 change-capture and apply adapters.
- Full bootstrap/reconciliation, dependency ordering and checkpoints.
- Patient identity matching, UUID mapping, tombstones/void semantics and resource-specific merge policies.
- Per-peer authentication/authorization, token rotation, mTLS/OAuth, rate limits and security review.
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

Health: `GET http://localhost:8090/actuator/health`

## API overview

All API routes except health require `Authorization: Bearer $SYNC_ADMIN_TOKEN`.

- `GET /api/v1/site` — local site identity.
- `GET /api/v1/peers` — list registered peers (tokens are never returned).
- `POST /api/v1/peers` — register/update a peer.
- `POST /api/v1/events` — enqueue a locally captured event.
- `POST /api/v1/peers/{siteId}/events` — receive an event from a peer (initial prototype uses the admin bearer gate; replace with peer-specific auth before production).
- `GET /api/v1/inbox` — inspect received event metadata.
- `GET /api/v1/conflicts` — inspect open conflicts.

See [docs/PROTOCOL.md](docs/PROTOCOL.md), [docs/ROADMAP.md](docs/ROADMAP.md), and [docs/OPERATIONS.md](docs/OPERATIONS.md).
