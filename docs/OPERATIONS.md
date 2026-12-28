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


For a two-site staging setup (one local/on-premises agent and one cloud agent), VPN/TLS connectivity, peer registration, synthetic event verification and optional OpenMRS connector configuration, see [Two-site deployment and synchronization smoke test](TWO_SITE_DEPLOYMENT.md). This procedure is not production approval.
