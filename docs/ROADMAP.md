# Roadmap

## Agent foundation
- [x] Java service, PostgreSQL schema, peer registry and event API.
- [x] Durable outbox/inbox tables and duplicate-event protection.
- [x] Docker and Maven CI baseline.
- [ ] PostgreSQL integration tests and two-agent end-to-end tests.
- [x] Peer-specific authentication and outbound delivery.

## OpenMRS integration
- [ ] Audit Atomfeed/REST/FHIR2 compatibility and implement change capture.
- [ ] Apply adapter through supported OpenMRS REST/FHIR2 APIs only.
- [ ] Resource allowlist, validation, provenance and audit handling.
- [ ] Dependency-aware order for locations, concepts, patients, encounters, orders and observations.

## Correctness and operations
- [ ] Bootstrap snapshots and resumable reconciliation.
- [ ] Version vectors/checkpoints and resource-specific conflict policies.
- [ ] Voids, deletes, patient matching and UUID mapping.
- [ ] Dead-letter replay, admin UI, monitoring and audit exports.
- [ ] mTLS/OAuth, token rotation, load/partition/recovery tests and clinical acceptance.
