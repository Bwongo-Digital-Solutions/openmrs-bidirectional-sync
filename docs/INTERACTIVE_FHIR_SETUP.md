# Interactive OpenMRS FHIR service-account setup

Run this helper separately on **each OpenMRS host** (Site A and Site B). It can create a dedicated OpenMRS service account and least-privilege role through the supported OpenMRS REST API, validate FHIR access, and save the credentials to that host's private `.env`.

## Run

From the sync repository directory:

```bash
./scripts/configure-openmrs-fhir.sh
```

The shell entry point checks for Python 3 and Docker, resolves the repository paths automatically, and invokes the Python provisioning helper. It can be run from any working directory. If the executable bit is not set in a local checkout, use `bash scripts/configure-openmrs-fhir.sh`.

The helper prompts for:

- FHIR R4 base URL and OpenMRS REST v1 base URL.
- Sync-agent container name.
- Whether to create a new service account or use an existing dedicated read-only account.
- For automatic creation: OpenMRS administrator username/password (password hidden), service-account username/password (password hidden), and the person's given/family name.

## Automatic account creation

Choose **1) Create a new dedicated read-only service account**. The helper uses the administrator credentials only for this provisioning session; it does not save them.

It uses the supported OpenMRS REST endpoints to:

1. Inspect the built-in `Authenticated` role, whose privileges are granted to every logged-in user. It aborts if that role contains broad write/manage privileges.
2. Resolve the exact core privileges `Get Patients`, `Get Encounters` and `Get Observations`. It does not guess privilege names or create new privileges.
3. Create the `FHIR Source Read Only` role with exactly those three privileges and no inherited roles.
4. Create a new user with that role and a linked person record.
5. Test the new account against FHIR Patient, Encounter and Observation searches.

It refuses to overwrite an existing same-named user or alter an existing role that does not exactly match the expected privileges. If the role already exists and is an exact match, it can be reused. If any required privilege is unavailable or the Authenticated role looks unsafe, provisioning stops for manual review.

OpenMRS core defines roles as bundles of privileges, and FHIR resource access is guarded by those privileges. The required read privileges are the core privileges used for these resources. See the OpenMRS [Privileges and roles documentation](https://o3-docs.openmrs.org/en-US/docs/backend/privileges-and-roles/) and [REST API reference](https://rest.openmrs.org/).

## Existing account option

Choose **2) Use an existing dedicated read-only service account** if the account and its role were created manually or previously. The helper will validate access but cannot prove that the existing account has no extra privileges. Verify its effective roles in the OpenMRS UI.

## Credential handling and deployment

- Passwords are not echoed or printed.
- Temporary curl configuration and JSON request files are stored in a private temporary directory with restrictive permissions and removed automatically.
- Credentials are not passed in Docker command-line arguments or container environment variables during tests.
- Only after all three FHIR endpoints return HTTP 200 does the helper offer to update `.env`.
- It preserves unrelated settings and sets `.env` permissions to `600`.
- It explicitly keeps `SYNC_OPENMRS_FHIR_ENABLED=false` and `SYNC_OPENMRS_REST_APPLY_ENABLED=false`.
- After saving `.env`, it asks whether to apply the settings immediately or defer them. **Apply now** force-recreates only the sync-agent container (including the OpenMRS network overlay when present); it does not restart OpenMRS or MySQL. **Apply later** leaves the running container untouched; the new values take effect the next time the sync-agent is started or recreated.

## Safety gates

- Use a unique, strong service-account password on each site. Do not use the OpenMRS administrator account for FHIR polling.
- Review the created user's effective roles and privileges in OpenMRS after provisioning. The script checks the Authenticated role and creates a role without inherited roles, but site-specific modules and custom authorization behavior still require local review.
- Run separately on Site A and Site B. Credentials are site-specific and are never sent to GitHub or printed by the helper.
- The helper does not register the sync connector or enable source polling.
- Keep FHIR polling disabled until synthetic-data-only extraction is enforced or the source instance is confirmed to contain only synthetic records. The current source connector can otherwise read existing Patient, Encounter and Observation resources.
- Keep REST apply disabled until cross-site identity mapping and reference rewriting are implemented and validated.
- Do not commit `.env`.

If provisioning creates the account but the subsequent FHIR check fails, the helper does not save credentials. The account may already exist; inspect its role in OpenMRS, then rerun using option 2 after correcting the permissions. Do not repeatedly attempt to create the same username.
