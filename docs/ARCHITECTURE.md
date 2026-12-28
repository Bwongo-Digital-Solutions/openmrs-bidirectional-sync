# Architecture decision: standalone engine with optional connectors

- **Status:** Accepted
- **Decision:** The Standalone Sync Engine is the synchronization product. OpenMRS OMOD is an optional integration connector, not a required component.
- **Scope:** Applies to deployments, APIs, persistence, connector development and future interoperability work.

## Context

A synchronization system should not be coupled to the lifecycle, deployment model or release cadence of one OpenMRS installation. Facilities may not permit OMOD installation, may run different OpenMRS versions, or may need to integrate through database change streams or standards-based APIs. Distributed synchronization behavior should be implemented once and reused across connector types.

## Decision

Each participating facility runs an independently deployable sync engine with its own MySQL database. The engine owns:

- peer identity and registration;
- canonical event envelope and validation;
- durable inbox/outbox and delivery state;
- routing, retries, deduplication and loop prevention;
- source checkpoints and reconciliation;
- conflict detection and resolution policy;
- monitoring, audit metadata and operational APIs.

Connectors are replaceable integration boundaries:

1. **Optional OMOD connector:** semantic OpenMRS Core application-event capture and safe in-process application through OpenMRS services.
2. **Optional CDC connector:** committed database change capture, with durable offsets and resource-aware resolution.
3. **Optional REST/FHIR connector:** resource extraction, polling/reconciliation and inbound application through supported APIs.

The engine must never write directly to OpenMRS clinical tables. CDC is permitted as a read-side change source; it is not a destination write mechanism.

## Consequences

### Positive
- The engine can be deployed without installing an OMOD.
- Synchronization behavior is centralized and consistent across sites.
- Connector implementations can evolve independently.
- Future non-OpenMRS integrations do not require rewriting the synchronization core.
- Sync queues and retries are isolated from OpenMRS application availability and upgrades.

### Trade-offs
- Connectorless CDC requires schema-aware resource resolution and database operational privileges.
- REST/FHIR polling may have latency and coverage limitations.
- An OMOD remains the strongest option for semantic event capture and service-level application on compatible OpenMRS versions.
- Each connector requires compatibility, security and end-to-end tests.

## Guardrails

- No direct writes to OpenMRS clinical tables.
- No network calls inside clinical service transactions.
- Do not acknowledge source checkpoints before durable engine acceptance.
- Event IDs identify source changes; resource UUIDs identify clinical resources.
- Peer receipt is not equivalent to successful clinical application.
- Do not claim production readiness until capture, apply, reconciliation, conflict and recovery paths pass multi-site tests.

## Implementation sequence

1. Stabilize a connector-neutral ingestion contract and connector identity/checkpoint model.
2. Build the REST/FHIR resource integration and generic connector SPI.
3. Implement the optional OpenMRS Core 2.9 OMOD.
4. Add CDC only where measured coverage gaps justify it.
5. Complete bootstrap, reconciliation, resource-specific apply and conflict handling.
