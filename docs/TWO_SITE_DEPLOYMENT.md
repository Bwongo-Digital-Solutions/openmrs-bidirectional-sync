# Two-site deployment and synchronization smoke test

> **Status: staging / demonstration only. This is not a production deployment recipe.** The current project is not production-ready for live clinical synchronization. Use disposable OpenMRS installations and synthetic test patients only. Do not connect this guide to live patient databases.

This guide deploys two independent sync agents and two independent MySQL databases:

- **Site A:** local/on-premises server, behind a NAT or facility firewall.
- **Site B:** cloud VM with a stable DNS name and HTTPS endpoint.
- Each agent has a unique site ID, unique admin token, its own database credentials and a peer record for the other site.
- The two agents communicate directly over HTTPS. There is no central sync hub.

The guide first proves engine-to-engine event delivery into the remote inbox. That does **not** prove that an OpenMRS patient was created or updated. The optional Atomfeed and REST apply configuration is described separately and must be validated against the exact OpenMRS and module versions before use.

## 1. Network and security prerequisites

Both sync agents must be able to reach each other's configured base URL. A cloud VM generally cannot initiate a connection to a local server behind NAT unless the local site has a reachable endpoint or both sites are connected through a private network.

Recommended topology:

1. Create a private site-to-site VPN (for example, WireGuard or an equivalent managed overlay) between the cloud VM and the local server.
2. Give each sync agent a stable VPN address or private DNS name.
3. Put each agent behind a TLS reverse proxy. Use certificates trusted by the other peer. Use HTTPS base URLs in the peer registry.
4. Restrict the sync-agent port and reverse-proxy access with host/cloud firewalls so only the VPN and approved operator addresses can reach it.
5. Do not expose MySQL port 3306 to the internet. MySQL should be reachable only by the local Compose network and authorized backup/monitoring systems.
6. Do not expose the admin API publicly. It shares the same service listener as peer delivery; use network restrictions as well as bearer tokens.

If using public DNS instead of a VPN, both sites need stable, firewall-approved HTTPS endpoints and a reviewed inbound access policy. Do not assume that a local server can receive cloud-initiated traffic through NAT.

The Compose file publishes the application on host port 8090. Bind it only to loopback when a reverse proxy runs on the same host (for example, change the mapping to `127.0.0.1:8090:8090`) and let the proxy provide TLS. If the proxy is on a separate VPN host, bind/firewall the application port to the private interface only.

## 2. Prepare two hosts

On both hosts install Docker Engine and the Docker Compose plugin. Clone the repository and check out the same tested commit:

```bash
git clone https://github.com/Bwongo-Digital-Solutions/openmrs-bidirectional-sync.git
cd openmrs-bidirectional-sync
git checkout main
```

For a controlled staging test, pin both hosts to the same reviewed commit SHA rather than allowing them to drift independently.

## 3. Create independent secrets

Generate separate admin and database secrets for each site. Generate one shared peer token for this two-site relationship. The peer token must be identical in the two peer records because A uses it when sending to B, and B uses it when sending to A.

Run on a trusted operator workstation:

```bash
# Run each command once and save the output in your secrets manager.
openssl rand -hex 32  # ADMIN_TOKEN_A
openssl rand -hex 32  # DB_PASSWORD_A
openssl rand -hex 32  # MYSQL_ROOT_PASSWORD_A
openssl rand -hex 32  # ADMIN_TOKEN_B
openssl rand -hex 32  # DB_PASSWORD_B
openssl rand -hex 32  # MYSQL_ROOT_PASSWORD_B
openssl rand -hex 32  # PEER_SHARED_TOKEN_AB (same value configured in both peer records)
```

Do not commit either site's `.env` file or put real secrets in shell history, tickets or documentation. Use unique database and admin secrets on A and B. The shared peer token is the only credential intentionally shared by this pair.

## 4. Configure Site A (local/on-premises)

On the local host, copy the sample environment file:

```bash
cp .env.example .env
chmod 600 .env
```

Set at least the following values in `.env`:

```dotenv
SYNC_SITE_ID=site-a
SYNC_ADMIN_TOKEN=<ADMIN_TOKEN_A>
SYNC_DELIVERY_INTERVAL_MS=5000
SYNC_MAX_ATTEMPTS=12

SERVER_PORT=8090
SPRING_DATASOURCE_URL=jdbc:mysql://db:3306/sync?useUnicode=true&characterEncoding=utf8&serverTimezone=UTC
SPRING_DATASOURCE_USERNAME=sync
SPRING_DATASOURCE_PASSWORD=<DB_PASSWORD_A>
MYSQL_ROOT_PASSWORD=<MYSQL_ROOT_PASSWORD_A>

OPENMRS_ATOMFEED_ENABLED=false
OPENMRS_REST_APPLY_ENABLED=false
```

Keep the remaining optional connector variables blank/disabled for the first engine-only smoke test. Start the stack:

```bash
docker compose up -d --build
docker compose ps
docker compose logs -f sync-agent
```

Check health locally:

```bash
curl --fail http://127.0.0.1:8090/actuator/health
curl --fail -H "Authorization: Bearer <ADMIN_TOKEN_A>" http://127.0.0.1:8090/api/v1/site
```

The site response must identify `site-a`. Configure the local reverse proxy/VPN endpoint and confirm that Site B can reach the final HTTPS base URL, for example `https://sync-a.vpn.example`.

## 5. Configure Site B (cloud VM)

Repeat the deployment on the cloud VM, with its own clone and `.env`. Use different credentials and a different site ID:

```dotenv
SYNC_SITE_ID=site-b
SYNC_ADMIN_TOKEN=<ADMIN_TOKEN_B>
SYNC_DELIVERY_INTERVAL_MS=5000
SYNC_MAX_ATTEMPTS=12

SERVER_PORT=8090
SPRING_DATASOURCE_URL=jdbc:mysql://db:3306/sync?useUnicode=true&characterEncoding=utf8&serverTimezone=UTC
SPRING_DATASOURCE_USERNAME=sync
SPRING_DATASOURCE_PASSWORD=<DB_PASSWORD_B>
MYSQL_ROOT_PASSWORD=<MYSQL_ROOT_PASSWORD_B>

OPENMRS_ATOMFEED_ENABLED=false
OPENMRS_REST_APPLY_ENABLED=false
```

Then:

```bash
chmod 600 .env
docker compose up -d --build
docker compose ps
curl --fail http://127.0.0.1:8090/actuator/health
curl --fail -H "Authorization: Bearer <ADMIN_TOKEN_B>" http://127.0.0.1:8090/api/v1/site
```

Configure the cloud reverse proxy with a valid TLS certificate and stable URL, for example `https://sync-b.example.org`. Confirm that Site A can reach this URL over the intended network path.

## 6. Register each other as peers

Let:

- `SYNC_A_URL` be Site A's HTTPS base URL reachable from Site B, with no trailing slash.
- `SYNC_B_URL` be Site B's HTTPS base URL reachable from Site A, with no trailing slash.
- `PEER_SHARED_TOKEN_AB` be the same long random token on both peer records.

Register Site B on Site A:

```bash
curl --fail-with-body -i -X POST "$SYNC_A_URL/api/v1/peers" \
  -H "Authorization: Bearer <ADMIN_TOKEN_A>" \
  -H "Content-Type: application/json" \
  -d '{
    "siteId": "site-b",
    "baseUrl": "'"$SYNC_B_URL"'",
    "sharedToken": "<PEER_SHARED_TOKEN_AB>",
    "enabled": true
  }'
```

Register Site A on Site B:

```bash
curl --fail-with-body -i -X POST "$SYNC_B_URL/api/v1/peers" \
  -H "Authorization: Bearer <ADMIN_TOKEN_B>" \
  -H "Content-Type: application/json" \
  -d '{
    "siteId": "site-a",
    "baseUrl": "'"$SYNC_A_URL"'",
    "sharedToken": "<PEER_SHARED_TOKEN_AB>",
    "enabled": true
  }'
```

Both requests should return HTTP 204. Use the actual environment variables/secret-manager injection in your shell; do not literally paste the angle-bracket placeholders. The peer shared token is stored by the engine to authenticate outbound deliveries. Treat it as a secret.

Verify each peer list. These responses should not expose shared tokens:

```bash
curl --fail -H "Authorization: Bearer <ADMIN_TOKEN_A>" "$SYNC_A_URL/api/v1/peers"
curl --fail -H "Authorization: Bearer <ADMIN_TOKEN_B>" "$SYNC_B_URL/api/v1/peers"
```

Each site should list the other as enabled, with the correct reachable HTTPS base URL.

## 7. Send a synthetic event from Site A and verify Site B receives it

This step tests the sync engine's peer delivery path only. It does not create a patient in OpenMRS because the destination apply connector is disabled.

Generate a unique UUID for the test event and resource:

```bash
EVENT_ID=$(cat /proc/sys/kernel/random/uuid)
RESOURCE_UUID=$(cat /proc/sys/kernel/random/uuid)
```

Submit the event to Site A:

```bash
curl --fail-with-body -i -X POST "$SYNC_A_URL/api/v1/events" \
  -H "Authorization: Bearer <ADMIN_TOKEN_A>" \
  -H "Content-Type: application/json" \
  -d '{
    "eventId": "'"$EVENT_ID"'",
    "originSiteId": "site-a",
    "resourceType": "Patient",
    "resourceUuid": "'"$RESOURCE_UUID"'",
    "operation": "UPSERT",
    "baseVersion": "staging-demo-1",
    "payload": {
      "uuid": "'"$RESOURCE_UUID"'",
      "display": "SYNTHETIC SYNC TEST - NOT A REAL PATIENT"
    },
    "visitedSites": ["site-a"]
  }'
```

The API should return HTTP 202 for a newly queued event. The scheduled delivery worker will send it to Site B.

Check Site B's inbox:

```bash
curl --fail -H "Authorization: Bearer <ADMIN_TOKEN_B>" "$SYNC_B_URL/api/v1/inbox"
```

Find the matching `eventId`. Its initial processing status should be `RECEIVED` when no destination apply connector is enabled. Check Site A's delivery/outbox state in the MySQL database or operational metrics/logs. A successful HTTP acknowledgement means the event was durably accepted by Site B; it does not mean a clinical resource was applied.

Repeat in the opposite direction by submitting an event to Site B with `originSiteId: "site-b"` and checking Site A's inbox.

## 8. Optional: connect the agents to non-production OpenMRS installations

Only proceed after the engine-only test succeeds. Use disposable OpenMRS databases and synthetic records. Verify the exact Atomfeed and REST endpoints, authentication, permissions, resource representations and module versions first.

### 8.1 Enable the Atomfeed source on Site A

Register an Atomfeed connector on Site A using the admin API:

```bash
curl --fail-with-body -X POST "$SYNC_A_URL/api/v1/connectors" \
  -H "Authorization: Bearer <ADMIN_TOKEN_A>" \
  -H "Content-Type: application/json" \
  -d '{
    "connectorId": "openmrs-atomfeed",
    "connectorType": "ATOMFEED",
    "displayName": "Site A OpenMRS Atomfeed"
  }'
```

Save the one-time token returned by the API. Set these values in Site A's `.env`:

```dotenv
OPENMRS_ATOMFEED_ENABLED=true
OPENMRS_ATOMFEED_CONNECTOR_ID=openmrs-atomfeed
OPENMRS_ATOMFEED_CONNECTOR_TOKEN=<TOKEN_RETURNED_WHEN_REGISTERING>
OPENMRS_ATOMFEED_FEED_URL=https://<SITE_A_OPENMRS_HOST>/<OPENMRS_CONTEXT>/ws/atomfeed/patient/recent
OPENMRS_ATOMFEED_USERNAME=<READ_ONLY_OPENMRS_SYNC_USERNAME>
OPENMRS_ATOMFEED_PASSWORD=<READ_ONLY_OPENMRS_SYNC_PASSWORD>
OPENMRS_ATOMFEED_POLL_INTERVAL_MS=15000
```

Use the real Atomfeed endpoint exposed by the installed OpenMRS/Atomfeed modules; the path above is an example, not a universal endpoint. If the feed is accessible without Basic authentication, leave the username/password blank. Restart the Site A agent after changing environment values:

```bash
docker compose up -d --force-recreate sync-agent
docker compose logs -f sync-agent
```

The current Atomfeed connector emits UPSERT events only. It is not a complete change feed for every OpenMRS resource or operation, and it does not perform full-history bootstrap.

### 8.2 Enable REST destination apply on Site B

Set these values in Site B's `.env`:

```dotenv
OPENMRS_REST_APPLY_ENABLED=true
OPENMRS_REST_BASE_URL=https://<SITE_B_OPENMRS_HOST>/<OPENMRS_CONTEXT>/ws/rest/v1
OPENMRS_REST_USERNAME=<DEDICATED_NONPRODUCTION_SYNC_USERNAME>
OPENMRS_REST_PASSWORD=<DEDICATED_NONPRODUCTION_SYNC_PASSWORD>
OPENMRS_REST_RESOURCE_ALLOWLIST=Patient
OPENMRS_REST_APPLY_INTERVAL_MS=3000
```

Start with the narrowest allowlist possible (for example, `Patient`) and a dedicated non-production OpenMRS account with only the permissions required for that test. Restart the Site B agent:

```bash
docker compose up -d --force-recreate sync-agent
docker compose logs -f sync-agent
```

Create a synthetic test patient in Site A using the normal OpenMRS UI/API. Confirm that its Atomfeed entry is captured, that Site A accepts and delivers the event, and that Site B's inbox transitions through its apply lifecycle. Then verify the resource in Site B through the OpenMRS REST API/UI and inspect agent logs for failures.

**Critical limitations:** the current REST destination adapter is an initial generic implementation, not a validated clinical merge engine. It preserves resource UUIDs, which can collide across independently populated sites. Patient identity matching, UUID mapping, provenance, resource-specific validation, dependency ordering, full reconciliation and safe conflict resolution are incomplete. Do not enable write-back between live facilities or allow broad resource types based on this demonstration alone. Validate create/update behavior and all permissions on the exact OpenMRS release first.

## 9. Outage and recovery smoke test

With only synthetic data:

1. Temporarily block Site A's network path to Site B (or stop the Site B sync-agent service).
2. Submit a new synthetic event to Site A.
3. Confirm it remains queued/pending on Site A and is not reported as delivered.
4. Restore Site B and the network path.
5. Confirm the retry worker eventually delivers the event and it appears in Site B's inbox.
6. Submit the exact same event ID again and verify duplicate handling does not create a second inbox row.
7. Inspect logs and MySQL state on both sides. Do not infer successful OpenMRS application solely from a successful peer HTTP response.

## 10. Operations and rollback

- Back up each site's sync MySQL database independently and test restoration before any extended staging exercise.
- Treat inbox/outbox payloads and backups as sensitive health data, even in staging.
- Monitor agent logs, health endpoint, inbox state, delivery retries and dead-letter queues.
- Keep the two site IDs stable. Changing a site ID after events have been exchanged can break origin identity and peer authentication assumptions.
- To stop the demonstration, disable the peer records or stop the sync-agent containers. Preserve database volumes until the test evidence and logs have been reviewed.
- Do not delete or replay failed clinical events until the cause is understood and the replay is approved by the responsible operator.

## 11. Production release gates

Before a live deployment, the project still needs, at minimum:

- repeatable two-agent/two-MySQL end-to-end tests over actual HTTP, including bidirectional delivery, duplicates, restarts, partitions and recovery;
- validated source capture coverage and safe destination apply for each supported OpenMRS version and resource type;
- full initial bootstrap, resumable reconciliation and ongoing drift detection;
- patient identity strategy, UUID mapping, resource provenance and dependency-aware apply;
- resource-specific conflict, void, delete and tombstone semantics;
- authentication hardening (for example, mTLS or an equivalent reviewed transport trust model), credential rotation, rate limiting, audit exports and security review;
- load, backup/restore, disaster-recovery and multi-site clinical acceptance testing;
- operational monitoring, alerting, incident response and data-retention procedures.

Until those gates are met, use this guide only for isolated staging demonstrations with synthetic data.
