# Roadmap

The Standalone Sync Engine is the product and owns distributed synchronization behavior. Connectors are optional integration mechanisms; an OMOD is not required to deploy or operate the engine.

## Standalone engine foundation
- [x] Java/Spring Boot service, MySQL 8.4 schema, peer registry and event API.
- [x] Durable outbox/inbox tables and duplicate-event protection.
- [x] MySQL integration tests and Docker/Maven CI baseline.
- [x] Peer-specific authentication and outbound delivery with retries.
- [x] Initial event envelope and origin/visited-site loop protection.
- [x] Generic source-ingestion API, durable connector registration, independent credentials and connector health.
- [x] Two-agent HTTP end-to-end test with independent MySQL databases, bidirectional exchange and duplicate-delivery verification.\n- [ ] Network-partition/outage recovery, process restart and persistent-queue recovery tests.

## Connector framework and OpenMRS integration
- [x] Define a source connector SPI and stable source identity/checkpoint contract.
- [x] First optional OpenMRS Atomfeed polling connector: feed parsing, REST resource retrieval, normalized UPSERT events, connector-specific authentication and durable entry cursors.
- [ ] Optional OpenMRS Core 2.9 OMOD: typed application-event capture and inbound apply through OpenMRS services.
- [ ] Optional connectorless MySQL CDC/Debezium source with durable offsets, table filtering and resource resolution.
- [ ] Complete Atomfeed support for delete/void events, full-history bootstrap, configurable feed sets and source-specific reconciliation.
- [x] Initial optional OpenMRS REST destination apply adapter for allowlisted Patient, Person, Encounter and Obs resources; durable retries and explicit applied/dead states.\n- [ ] Full resource-specific validation, UUID mapping, provenance, dependency ordering and FHIR destination adapters; no direct clinical database writes.
- [ ] Resource allowlist, validation, provenance and audit handling.
- [ ] Dependency-aware order for locations, concepts, patients, encounters, orders and observations.

## Correctness and resilience
- [ ] Bootstrap snapshots and resumable reconciliation.
- [x] Source checkpoints advanced only after durable engine acceptance.
- [ ] Version vectors/checkpoints and resource-specific conflict policies.
- [ ] Voids, deletes, patient matching, UUID mapping and tombstones (DELETE/VOID deliberately disabled in the REST adapter until semantics are validated).
- [ ] Loop prevention across multi-hop peer networks.
- [x] Authenticated dead-letter replay for inbox events, with replay audit fields and MySQL integration coverage.
- [ ] Monitoring, audit exports and operational runbooks.
- [ ] mTLS/OAuth, token rotation, rate limits, load/partition/recovery tests and clinical acceptance.

## Release gates

Do not describe the product as production-ready until source capture, inbound resource application, bootstrap/reconciliation, conflict handling, security review and multi-site clinical acceptance have passed end-to-end tests against supported OpenMRS versions.
