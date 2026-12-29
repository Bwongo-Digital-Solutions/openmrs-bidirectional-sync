# Operations

- Deploy one sync agent and its dedicated MySQL 8.4 database per OpenMRS site. Do not point it at or share the OpenMRS clinical database.
- Configure a unique `SYNC_SITE_ID` and long random `SYNC_ADMIN_TOKEN` per site.
- Register each peer on both sides. Use the same high-entropy shared token in each site's peer registration for the other site. Never expose shared tokens in peer-list responses or logs.
- Put the service behind TLS and restrict network access. The inbound event endpoint authenticates using the registered origin peer's shared token; management and administrative endpoints use the local admin token.
- Delivery retries use exponential backoff, capped at one hour, and stop after `SYNC_MAX_ATTEMPTS`. Inspect delivery and outbox states in MySQL when troubleshooting dead-letter events.
- Back up the sync MySQL database and test restore. It contains clinical event payloads and is health data; apply the same access, retention and encryption controls as other clinical data.
- Monitor `/actuator/health`, `/api/v1/metrics/summary`, inbox growth, unresolved conflicts and dead deliveries.
- Use HTTPS for peer base URLs in production. The sender currently accepts the configured base URL as supplied; enforce outbound network egress controls to prevent unsafe destinations.
- Do not enable clinical write-back until an OpenMRS apply adapter, conflict workflow and audit behavior pass site acceptance tests.

## Site control scripts

Run these commands from the cloned repository root. The scripts load the local `.env` file; keep it private (`chmod 600 .env`) and use shell-safe generated secrets. Install Docker Engine, the Docker Compose plugin, curl and jq (jq is needed for peer/connector registration).

```bash
cp .env.example .env
chmod 600 .env
# Edit .env and replace every sample secret before starting.
./scripts/start.sh
./scripts/status.sh
./scripts/logs.sh
./scripts/stop.sh
./scripts/restart.sh
```

The main command provides additional operations:

```bash
./scripts/sync.sh health
./scripts/sync.sh site
./scripts/sync.sh peers
./scripts/sync.sh peer-status
./scripts/sync.sh metrics
./scripts/sync.sh inbox
./scripts/sync.sh conflicts
./scripts/sync.sh dashboard
```

### Connect this site to another site

Run on each site to create the reciprocal peer record. Use the remote sync-agent HTTPS/VPN URL, not the remote OpenMRS URL. Use the same pair-specific shared token on both records; keep the local admin token and peer token out of command-line arguments and source control.

```bash
export PEER_SITE_ID=site-b
export PEER_BASE_URL=https://sync-b.example.org
export PEER_SHARED_TOKEN="$(openssl rand -hex 32)" # generate once, securely share with the other site
./scripts/connect-site.sh
```

On Site B, repeat with `PEER_SITE_ID=site-a`, Site A's reachable sync-agent URL, and the exact same `PEER_SHARED_TOKEN`. The dashboard is available at `http://localhost:8090/` by default. Open it through the site's HTTPS reverse proxy for remote administration.

The dashboard requests the authenticated local site, metrics, inbox and conflict APIs and polls peer health every 10 seconds. Animated green indicators mean the remote `/actuator/health` endpoint responded healthy; red/amber/grey indicate offline, unhealthy or disabled. **Reachability is not proof of successful event delivery or clinical application.** The dashboard stores the admin token in the current browser tab's session storage only. Do not use it on a shared workstation or expose the dashboard publicly.

`stop` stops containers without deleting persistent database data. `down` removes containers and network but retains the named MySQL volume. Do not use `docker compose down -v` unless intentionally deleting the sync database after a verified backup.

For a two-site staging setup (one local/on-premises agent and one cloud agent), VPN/TLS connectivity, peer registration, synthetic event verification and optional OpenMRS connector configuration, see [Two-site deployment and synchronization smoke test](TWO_SITE_DEPLOYMENT.md). This procedure is not production approval.


## Container build troubleshooting

The application image runs as the non-root numeric UID `10001`; the Dockerfile intentionally does not create a named `sync` account. Some Java base-image variants already contain an account named `sync`, and attempting to create it again can fail the image build with `useradd: user 'sync' already exists`.

After pulling this fix, rebuild and start the stack with:

```bash
git pull origin main
./scripts/start.sh
docker compose ps
curl -i http://127.0.0.1:8090/actuator/health
```

The health endpoint should return HTTP 200 with status `UP`. Keep the `.env` file private and do not commit site-specific credentials or peer tokens.


### Dead-letter replay

The `replay EVENT_ID` command applies only to a dead-letter **inbound inbox** event. It does not retry an outbound peer delivery.

For a dead outbound delivery, use the admin-protected endpoint or CLI command:

```bash
./scripts/sync.sh replay-delivery EVENT_ID PEER_SITE_ID
```

This operation is permitted only when that event's delivery to the specified peer is in `DEAD` state. It resets that delivery's retry counter, schedules it immediately, and writes a durable audit record containing the previous attempt count, last error and operator-supplied reason (when provided). It does not replay or alter the inbound inbox record. Confirm the destination peer is reachable and its credentials are correct before replaying.
