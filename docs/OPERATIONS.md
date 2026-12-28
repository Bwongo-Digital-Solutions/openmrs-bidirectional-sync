# Operations

- Deploy one sync agent and its dedicated MySQL 8.4 database per OpenMRS site. Do not point it at or share the OpenMRS clinical database.
- Configure a unique SYNC_SITE_ID and long random SYNC_ADMIN_TOKEN per site.
- Keep secrets out of source control; use a secret manager in production.
- Put the service behind TLS and restrict network access. The current prototype gates inbound routes with the admin token; peer-scoped authentication is a production blocker.
- Back up the sync MySQL database and test restore. It contains clinical event payloads and is health data; apply the same access, retention and encryption controls as other clinical data.
- Monitor /actuator/health, /api/v1/metrics/summary, inbox growth and unresolved conflicts.
- Do not enable clinical write-back until an OpenMRS apply adapter, conflict workflow and audit behavior pass site acceptance tests.
