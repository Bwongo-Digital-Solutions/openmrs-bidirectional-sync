# Optional OpenMRS Docker network attachment

The sync engine can run independently of OpenMRS. For installations where an OpenMRS backend runs in another Docker Compose project on the same host, use the optional Compose overlay in this directory.

The overlay attaches **only `sync-agent`** to the existing OpenMRS network. The sync agent remains on its own project default network for MySQL access. The sync database is not attached to the OpenMRS network, and no OpenMRS service or database needs to be restarted.

## 1. Identify the existing OpenMRS network

On the OpenMRS host:

```bash
docker network ls
```

Use the network created by the OpenMRS Compose project, usually `<compose-project>_default`. Confirm it exists before deploying:

```bash
docker network inspect <OPENMRS_DOCKER_NETWORK>
```

## 2. Configure the site-specific network

Copy the sample environment file if this is a new installation:

```bash
cp .env.example .env
chmod 600 .env
```

Set the actual network name in the site's private `.env` file:

```dotenv
OPENMRS_DOCKER_NETWORK=<actual-existing-openmrs-network>
```

Do not commit `.env`; it contains site-specific credentials.

Examples:

- A ClinicHIS deployment might use `openmrs-distro-clinichis_default`.
- A ClinicEMR deployment might use `openmrs-distro-clinicemr_default`.

These are examples only. Use the network name that exists on the target host.

## 3. Create or recreate the sync agent with the overlay

Always include both Compose files when deploying an OpenMRS-connected sync agent:

```bash
docker compose \
  -f docker-compose.yml \
  -f docker-compose.openmrs.yml \
  config --quiet

docker compose \
  -f docker-compose.yml \
  -f docker-compose.openmrs.yml \
  up -d --build
```

The external network must already exist. Compose will fail rather than silently create a different network if the configured external network is missing.

Use the same two-file command for later operations that recreate the sync agent, including upgrades and configuration changes:

```bash
docker compose \
  -f docker-compose.yml \
  -f docker-compose.openmrs.yml \
  up -d --no-deps --force-recreate sync-agent
```

For a standalone deployment that does not need direct Docker-network access to OpenMRS, continue using the base `docker-compose.yml` alone.

## 4. Verify connectivity

Check that the sync agent is attached to both networks:

```bash
docker inspect openmrs-bidirectional-sync-sync-agent-1 \
  --format '{{range $name, $net := .NetworkSettings.Networks}}{{println $name $net.IPAddress}}{{end}}'
```

Then test the FHIR metadata endpoint from the sync agent's network namespace (replace the container name if your Compose project uses a different name):

```bash
docker run --rm \
  --network container:openmrs-bidirectional-sync-sync-agent-1 \
  curlimages/curl:8.12.1 \
  -sS --connect-timeout 10 --max-time 30 \
  -o /dev/null \
  -w 'HTTP_STATUS=%{http_code} TOTAL_TIME=%{time_total}s\\n' \
  http://backend:8080/openmrs/ws/fhir2/R4/metadata
```

An HTTP 200 confirms that Docker DNS, network routing and the FHIR metadata endpoint are reachable. It does not enable FHIR polling or clinical writes. Keep source polling and destination apply disabled until connector credentials, identity mapping and safe reference handling have been reviewed and tested.

## Notes

- The external OpenMRS network is not created or managed by this project; it must be created by the OpenMRS Compose deployment.
- The network name is supplied per site through `OPENMRS_DOCKER_NETWORK`, so the same repository configuration works across differently named facility networks.
- Do not attach the sync database to the OpenMRS network.
- Docker Compose does not automatically attach arbitrary containers created outside this Compose configuration. This overlay applies to every sync-agent container created/recreated using the documented two-file Compose command.
