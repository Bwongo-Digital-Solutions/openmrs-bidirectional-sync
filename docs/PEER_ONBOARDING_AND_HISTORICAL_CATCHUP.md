# Peer onboarding and historical catch-up

## Default: future events only

Registering a peer creates or updates its connection details. It does **not** backfill old outbox events.
Events enqueued after registration create one delivery row for every configured peer, including a
temporarily disabled peer. Disabled peers retain pending deliveries and receive them after they are
re-enabled. This prevents a temporary disablement from silently losing events.

If an event is created when no peer is registered, its outbox status is `NO_DESTINATION`, not
`DELIVERED`. Registering a peer later does not automatically send that event.

Peer registration and catch-up endpoints require the sync agent's admin bearer token. Never use the
development default token in a deployed environment. Keep the API reachable only through the
trusted site-to-site network.

## Explicit historical catch-up

Historical catch-up schedules deliveries for events already present in the local `sync_outbox`.
It selects by the event's `sync_outbox.created_at` timestamp (when the sync engine accepted the event), not by a patient's encounter date or the clinical resource's own date. It does not query OpenMRS directly and does not create missing historical source events. If older
OpenMRS records have not yet been extracted into the outbox, first complete a separately reviewed
FHIR source backfill/polling process. This endpoint only schedules transport of already captured
events.

Request:

```http
POST /api/v1/peers/{peerSiteId}/catch-up
Authorization: Bearer <SYNC_ADMIN_TOKEN>
Content-Type: application/json
```

Example:

```json
{
  "from": "2026-01-01T00:00:00Z",
  "until": "2026-02-01T00:00:00Z",
  "limit": 500,
  "offset": 0,
  "reason": "Approved staging history transfer for Site B"
}
```

- The interval is inclusive at `from` and exclusive at `until`.
- `limit` is required and must be 1–5000.
- `offset` is required and must be 0–1,000,000. Use the next offset to page through the
  stable ordering by outbox creation time and event ID.
- An operator reason (1–500 characters) is mandatory.
- Only events originating at this site are selected.
- Repeating the same request is idempotent for deliveries because each event/peer pair is unique.
  The request is still written to the catch-up audit table.
- The endpoint returns the number of new delivery rows created. A result of zero can mean the
  selected page is empty or those event/peer deliveries already existed.
- A disabled peer's queued deliveries remain pending until the peer is enabled.
- The operation schedules transport only. It does not enable source polling or destination clinical
  apply, and successful transport does not prove that a clinical record was applied at the peer.

## Outbox status meaning

- `NO_DESTINATION`: no delivery row exists for the event. Operator-authorized catch-up can add one.
- `PENDING`: at least one peer delivery is pending, sending, or retrying.
- `DEAD`: no peer delivery remains pending, but at least one peer delivery is dead.
- `DELIVERED`: every recorded peer delivery is delivered.

Per-peer rows in `sync_delivery` remain the source of truth. The outbox status is only an aggregate
summary and must not be used to hide per-peer delivery failures.

## Safe staging sequence

1. Keep `OPENMRS_FHIR_ENABLED=false` and `OPENMRS_REST_APPLY_ENABLED=false`.
2. Register the peer with a unique site ID and a strong shared token.
3. Verify VPN reachability and the peer's sync-agent health endpoint.
4. For ordinary operation, allow new outbox events to create future deliveries.
5. For an approved historical transfer, identify the exact date interval and event volume first,
   then call the catch-up endpoint in bounded pages and record the operator reason.
6. Inspect per-peer delivery states and remote inbox acknowledgements. Do not interpret transport
   acknowledgement as clinical apply success.
7. Only proceed to clinical destination apply after identity mapping, cross-site reference rewriting,
   idempotency, and conflict handling have been reviewed and tested with synthetic data.

## Patient-first extraction boundary

The first clinical-data rollout is intentionally limited to FHIR `Patient` resources. The source
connector will not poll `Encounter` or `Observation` during this phase, including when its
resource polling method is invoked directly. This is an application-level guard, not merely an
operator convention.

This does **not** yet authorize clinical destination writes. Keep
`OPENMRS_FHIR_ENABLED=false` and `OPENMRS_REST_APPLY_ENABLED=false` until the patient mapping,
FHIR-to-OpenMRS representation, and idempotent destination create/update workflow have passed
synthetic integration tests.

The current FHIR initial lookback is a rolling window (30 days by default), not a full historical
patient census. Do not use it as a complete patient migration. A separate bounded patient bootstrap
with durable progress and operator audit is required before transferring the existing patient
population. The peer catch-up endpoint only transports events already in the outbox and does not
perform this source bootstrap.
