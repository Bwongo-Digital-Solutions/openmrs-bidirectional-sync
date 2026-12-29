# Interactive OpenMRS FHIR credential setup

Use this helper once on **each OpenMRS host** (Site A and Site B) to validate a dedicated read-only FHIR account and save its credentials to that site's private `.env`.

## Run

From the sync repository directory:

```bash
python3 scripts/configure-openmrs-fhir.py
```

The helper prompts for:

- FHIR R4 base URL (defaults to the value already in `.env`, or the common Docker-network URL).
- Dedicated read-only OpenMRS username.
- Password (hidden while typing).
- Sync-agent container name (defaults to `openmrs-bidirectional-sync-sync-agent-1`).

It tests Patient, Encounter and Observation searches from the sync-agent's Docker network namespace. Credentials are passed to a short-lived curl container through a temporary mode-600 config file, not command-line arguments or environment variables. The temporary file is removed automatically.

Only after all three endpoints return HTTP 200 does it offer to update `.env`. It preserves unrelated settings, sets file permissions to 600, and explicitly keeps:

```dotenv
SYNC_OPENMRS_FHIR_ENABLED=false
SYNC_OPENMRS_REST_APPLY_ENABLED=false
```

It then optionally recreates **only** the sync-agent to load the new environment. If `docker-compose.openmrs.yml` exists, it includes that overlay automatically. It does not restart OpenMRS, MySQL, or other services.

## Important safety notes

- Create a dedicated OpenMRS service account with only the read privileges required for Patient, Encounter and Observation. Do not use an administrator account. The helper rejects common administrator usernames, but cannot inspect OpenMRS roles or prove least privilege; verify the account's effective privileges in OpenMRS.
- Run separately on Site A and Site B. Credentials are site-specific and are never sent to GitHub or printed by the helper.
- The helper validates access only. It does not register a sync connector, enable source polling, or apply clinical data.
- Keep FHIR polling disabled until the synthetic-data-only extraction restriction has been implemented or the source instance is confirmed to contain only synthetic records. The current source connector can otherwise read existing Patient, Encounter and Observation resources.
- Keep REST apply disabled until cross-site identity mapping and reference rewriting are implemented and validated.
- Do not commit `.env`.
