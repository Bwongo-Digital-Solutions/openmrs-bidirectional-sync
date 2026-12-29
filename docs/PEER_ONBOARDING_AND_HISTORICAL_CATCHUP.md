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

## FHIR source extraction configuration

The connector binds Spring environment variables under the `sync` prefix. Therefore, use
`SYNC_OPENMRS_FHIR_*` names (not `OPENMRS_FHIR_*`). The same prefix rule applies to the
Atomfeed and REST destination properties. See `.env.example` for the complete variable list.

For each site, configure:
- `SYNC_OPENMRS_FHIR_ENABLED=false` until the connector is registered and credentials are verified.
- `SYNC_OPENMRS_FHIR_CONNECTOR_ID=openmrs-fhir`.
- `SYNC_OPENMRS_FHIR_CONNECTOR_TOKEN` with the one-time token returned by connector registration.
- `SYNC_OPENMRS_FHIR_BASE_URL` ending in `/openmrs/ws/fhir2/R4`.
- `SYNC_OPENMRS_FHIR_USERNAME` and `SYNC_OPENMRS_FHIR_PASSWORD` for an OpenMRS account with
  permission to search the required resources.
- `SYNC_OPENMRS_FHIR_INITIAL_LOOKBACK_DAYS`, page size, overlap and safety lag as appropriate.

Register the connector using the sync agent's authenticated
`POST /api/v1/connectors` endpoint with connector type `REST_FHIR`. The registration token is
shown only once; store it securely and never commit it to Git.

## Safe staging sequence

1. Keep `SYNC_OPENMRS_FHIR_ENABLED=false` and `SYNC_OPENMRS_REST_APPLY_ENABLED=false`.
2. Register the peer with a unique site ID and a strong shared token.
3. Verify VPN reachability and the peer's sync-agent health endpoint.
4. Register the FHIR connector on each site, store its one-time token securely, and verify the
   configured OpenMRS FHIR base URL and read permissions.
5. Enable FHIR source extraction only after both sites' configuration is validated. Extraction
   queues events in the local durable outbox; it does not create or update clinical records at the peer.
6. Inspect per-resource checkpoints, outbox events, per-peer delivery rows, and remote inbox
   acknowledgements. Do not interpret transport acknowledgement as clinical apply success.
7. For an approved historical transfer, identify the exact interval and event volume first, then use
   the audited peer catch-up endpoint in bounded pages. Remember that catch-up transports only events
   already present in the outbox.
8. Keep `SYNC_OPENMRS_REST_APPLY_ENABLED=false` until patient identity mapping, cross-site
   reference rewriting for Encounter and Observation, idempotency, and conflict handling have
   passed synthetic bidirectional integration tests.

## FHIR source extraction scope

The incremental FHIR R4 source connector polls all three configured resource streams:
`Patient`, `Encounter` and `Observation`. Each resource type has its own durable checkpoint,
overlap window and pagination cycle. A failure in one stream must not advance that stream's
checkpoint or prevent the other independent streams from being attempted.

The default initial lookback (30 days) is an incremental starting window, not a full historical
census. A separately bounded and audited source bootstrap is required when the complete historical
population must be extracted. The peer catch-up endpoint only transports events already present in
the local outbox; it does not query OpenMRS or create missing source events.
