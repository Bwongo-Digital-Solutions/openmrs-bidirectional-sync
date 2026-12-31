package org.bwongo.openmrs.sync.connector;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.model.SyncEvent;
import org.bwongo.openmrs.sync.service.ConnectorRegistryService;
import org.bwongo.openmrs.sync.service.FhirSourceCheckpointService;
import org.bwongo.openmrs.sync.service.FhirBundleStore;
import org.bwongo.openmrs.sync.service.SyncStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * Incremental FHIR R4 source connector. Patient, Encounter and Observation
 * each have an independent durable watermark. This connector extracts and
 * queues events only; it never applies clinical data.
 */
@Component
public class OpenMrsFhirConnector implements SourceConnector {
    private static final Logger log = LoggerFactory.getLogger(OpenMrsFhirConnector.class);
    private static final int MAX_PAGES_PER_RESOURCE = 500;
    private final SyncProperties properties;
    private final ConnectorRegistryService registry;
    private final FhirSourceCheckpointService checkpoints;
    private final SyncStore store;
    private final FhirBundleStore bundleStore;
    private final RestClient http;
    private final ObjectMapper json;

    public OpenMrsFhirConnector(SyncProperties properties, ConnectorRegistryService registry,
            FhirSourceCheckpointService checkpoints, SyncStore store, FhirBundleStore bundleStore,
            RestClient.Builder builder, ObjectMapper json) {
        this.properties = properties;
        this.registry = registry;
        this.checkpoints = checkpoints;
        this.store = store;
        this.bundleStore = bundleStore;
        this.http = builder.build();
        this.json = json;
    }

    @Override
    public String connectorId() {
        return properties.getOpenmrsFhirConnectorId();
    }

    @Scheduled(fixedDelayString = "${sync.openmrs-fhir-poll-interval-ms:30000}")
    @Override
    public void pollOnce() {
        if (!properties.isOpenmrsFhirEnabled()) return;
        String baseUrl = properties.getOpenmrsFhirBaseUrl();
        String token = properties.getOpenmrsFhirConnectorToken();
        if (baseUrl == null || baseUrl.isBlank() || token == null || token.isBlank()) {
            log.error("OpenMRS FHIR connector enabled but base URL or connector token is missing");
            return;
        }
        if (!registry.authenticate(connectorId(), token, "REST_FHIR")) {
            log.error("OpenMRS FHIR connector credentials are invalid, connector is disabled, or connector type is not REST_FHIR: {}", connectorId());
            return;
        }
        try {
            URI base = fhirBase(baseUrl);
            for (String resourceType : configuredResourceTypes()) {
                try {
                    pollResource(resourceType, base);
                } catch (Exception e) {
                    log.warn("OpenMRS FHIR {} poll failed for {}: {}", resourceType, connectorId(), e.toString());
                }
            }
        } catch (Exception e) {
            log.warn("OpenMRS FHIR poll could not start for {}: {}", connectorId(), e.toString());
        }
    }


    /**
     * Only the three currently supported patient-scoped resources may be
     * extracted under the synthetic-patient allowlist.
     */
    private List<String> configuredResourceTypes() {
        String configured = properties.getOpenmrsFhirResources();
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException("SYNC_OPENMRS_FHIR_RESOURCES must contain at least one supported resource type");
        }
        LinkedHashSet<String> resources = new LinkedHashSet<>();
        for (String item : configured.split(",")) {
            String resource = item.trim();
            if (!Set.of("Patient", "Encounter", "Observation").contains(resource)) {
                throw new IllegalArgumentException("FHIR synthetic-patient allowlisting currently supports only Patient, Encounter and Observation; rejected: " + item);
            }
            resources.add(resource);
        }
        if (resources.isEmpty()) {
            throw new IllegalStateException("SYNC_OPENMRS_FHIR_RESOURCES must contain at least one supported resource type");
        }
        return List.copyOf(resources);
    }

    /**
     * Explicit source-side UUID allowlist. Empty, malformed or oversized
     * lists fail closed; there is deliberately no unrestricted mode.
     */
    private List<String> configuredPatientUuids() {
        String configured = properties.getOpenmrsFhirPatientUuids();
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException("SYNC_OPENMRS_FHIR_PATIENT_UUIDS is empty; refusing unrestricted FHIR extraction");
        }
        LinkedHashSet<String> uuids = new LinkedHashSet<>();
        for (String item : configured.split(",")) {
            String uuid = item.trim().toLowerCase(Locale.ROOT);
            if (!uuid.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
                throw new IllegalArgumentException("Invalid OpenMRS patient UUID in SYNC_OPENMRS_FHIR_PATIENT_UUIDS: " + item);
            }
            uuids.add(uuid);
            if (uuids.size() > 100) {
                throw new IllegalArgumentException("SYNC_OPENMRS_FHIR_PATIENT_UUIDS may contain at most 100 UUIDs");
            }
        }
        if (uuids.isEmpty()) {
            throw new IllegalStateException("SYNC_OPENMRS_FHIR_PATIENT_UUIDS is empty; refusing unrestricted FHIR extraction");
        }
        return List.copyOf(uuids);
    }

    void pollResource(String resourceType, URI base) throws Exception {
        if (!configuredResourceTypes().contains(resourceType)) {
            throw new IllegalArgumentException("OpenMRS FHIR resource is not enabled in configuration: " + resourceType);
        }
        List<String> patientUuids = configuredPatientUuids();
        Instant cycleStarted = Instant.now();
        Instant previous = checkpoints.get(connectorId(), resourceType);
        Instant initial = cycleStarted.minus(Duration.ofDays(properties.getOpenmrsFhirInitialLookbackDays()));
        Instant lowerBound = (previous == null ? initial : previous)
                .minus(Duration.ofSeconds(properties.getOpenmrsFhirOverlapSeconds()));

        // Each UUID is queried separately. A resource checkpoint advances only
        // after every allowlisted patient's complete pagination chain succeeds.
        for (String patientUuid : patientUuids) {
            pollPatientScope(resourceType, patientUuid, base, lowerBound);
        }

        Instant watermark = cycleStarted.minus(Duration.ofSeconds(properties.getOpenmrsFhirSafetyLagSeconds()));
        if (previous == null || watermark.isAfter(previous)) {
            checkpoints.advance(connectorId(), resourceType, watermark);
        }
        log.info("Completed allowlisted FHIR {} extraction for {} patient(s) through {}",
                resourceType, patientUuids.size(), watermark);
    }

    private void pollPatientScope(String resourceType, String patientUuid, URI base,
            Instant lowerBound) throws Exception {
        URI page = searchUri(base, resourceType, patientUuid, lowerBound);
        Set<String> visitedPages = new HashSet<>();
        int pageCount = 0;
        while (page != null) {
            if (++pageCount > MAX_PAGES_PER_RESOURCE) {
                throw new IllegalStateException("FHIR pagination exceeded safety limit for " + resourceType);
            }
            if (!visitedPages.add(page.toString())) {
                throw new IllegalStateException("FHIR server returned a repeated next-page URL for " + resourceType);
            }
            BundlePage bundlePage = requestBundle(page, base);
            Map<String,Object> bundle = bundlePage.parsed();
            if (!"Bundle".equals(bundle.get("resourceType"))
                    || !"searchset".equals(bundle.get("type"))) {
                throw new IllegalStateException("FHIR search did not return a searchset Bundle for " + resourceType);
            }
            Object rawEntries = bundle.get("entry");
            if (rawEntries != null && !(rawEntries instanceof List<?>)) {
                throw new IllegalStateException("FHIR search Bundle entry must be an array for " + resourceType);
            }
            if (rawEntries instanceof List<?> entries) {
                for (int index = 0; index < entries.size(); index++) {
                    Object rawEntry = entries.get(index);
                    if (!(rawEntry instanceof Map<?,?> entry)) {
                        throw new IllegalStateException("FHIR search Bundle contains a malformed entry at index " + index);
                    }
                    Object rawSearch = entry.get("search");
                    String mode = null;
                    if (rawSearch != null) {
                        if (!(rawSearch instanceof Map<?,?> search)) {
                            throw new IllegalStateException("FHIR Bundle entry search must be an object at index " + index);
                        }
                        Object rawMode = search.get("mode");
                        if (rawMode != null) {
                            mode = rawMode.toString();
                            if (!Set.of("match", "include", "outcome").contains(mode)) {
                                throw new IllegalStateException("FHIR Bundle entry has unsupported search mode '" + mode + "'");
                            }
                        }
                    }
                    if (mode != null && !"match".equals(mode)) continue;

                    Object rawResource = entry.get("resource");
                    if (!(rawResource instanceof Map<?,?> resource)) {
                        throw new IllegalStateException("FHIR matching Bundle entry has no resource at index " + index);
                    }
                    Object actualType = resource.get("resourceType");
                    if (!resourceType.equals(actualType)) {
                        throw new IllegalStateException("FHIR " + resourceType + " search returned resourceType "
                                + actualType + " at entry " + index);
                    }
                    @SuppressWarnings("unchecked")
                    Map<String,Object> typedResource = (Map<String,Object>) resource;
                    if (!belongsToPatient(resourceType, typedResource, patientUuid)) {
                        throw new IllegalStateException("FHIR " + resourceType + " result is outside configured patient UUID allowlist");
                    }
                    enqueueResource(resourceType, typedResource);
                }
            }
            URI followingPage = nextPage(bundle, base);
            if (properties.isOpenmrsFhirBundleTransferEnabled()) {
                bundleStore.enqueue(connectorId(), resourceType, patientUuid, pageCount,
                        bundlePage.rawBytes());
            }
            page = followingPage;
        }
    }

    private boolean belongsToPatient(String resourceType, Map<String,Object> resource, String patientUuid) {
        if ("Patient".equals(resourceType)) {
            return patientUuid.equalsIgnoreCase(Objects.toString(resource.get("id"), ""));
        }
        Object rawSubject = resource.get("subject");
        if (!(rawSubject instanceof Map<?,?> subject)) return false;
        Object rawReference = subject.get("reference");
        if (rawReference == null) return false;
        String reference = rawReference.toString();
        return reference.matches("(?i)(?:.*/)?Patient/" + java.util.regex.Pattern.quote(patientUuid)
                + "(?:/_history/[^/]+)?");
    }

    private void enqueueResource(String resourceType, Map<String,Object> resource) {
        Object rawId = resource.get("id");
        if (rawId == null || rawId.toString().isBlank()) {
            throw new IllegalStateException("FHIR " + resourceType + " resource has no logical id");
        }
        String resourceId = rawId.toString();
        Map<String,Object> meta = resource.get("meta") instanceof Map<?,?> value
                ? castMap(value) : Map.of();
        Object rawUpdated = meta.get("lastUpdated");
        if (rawUpdated == null || rawUpdated.toString().isBlank()) {
            throw new IllegalStateException("FHIR " + resourceType + "/" + resourceId + " has no meta.lastUpdated");
        }
        Instant updated;
        try {
            updated = OffsetDateTime.parse(rawUpdated.toString()).toInstant();
        } catch (Exception e) {
            throw new IllegalStateException("Invalid FHIR meta.lastUpdated for " + resourceType + "/" + resourceId, e);
        }
        String version = meta.get("versionId") == null ? "" : meta.get("versionId").toString();
        String identity = properties.getSiteId() + "|" + resourceType + "|" + resourceId + "|"
                + version + "|" + updated;
        UUID eventId = UUID.nameUUIDFromBytes(identity.getBytes(StandardCharsets.UTF_8));
        SyncEvent event = new SyncEvent(eventId, properties.getSiteId(), resourceType, resourceId,
                "UPSERT", version.isBlank() ? updated.toString() : version, resource, List.of());
        store.enqueue(event);
    }

    private BundlePage requestBundle(URI uri, URI base) {
        requireSameOriginAndPath(base, uri);
        byte[] body = http.get().uri(uri).accept(MediaType.parseMediaType("application/fhir+json"))
                .headers(headers -> headers.setBasicAuth(
                        properties.getOpenmrsFhirUsername(), properties.getOpenmrsFhirPassword()))
                .retrieve().body(byte[].class);
        if (body == null || body.length == 0) {
            throw new IllegalStateException("OpenMRS FHIR returned an empty Bundle response");
        }
        try {
            // Parse the byte array for validation, but retain the untouched
            // response bytes for durable storage and peer-to-peer transport.
            Map<String,Object> parsed = json.readValue(body, new TypeReference<Map<String,Object>>() {});
            return new BundlePage(body, parsed);
        } catch (Exception e) {
            throw new IllegalStateException("Unable to parse OpenMRS FHIR Bundle", e);
        }
    }

    private record BundlePage(byte[] rawBytes, Map<String,Object> parsed) {
        private BundlePage {
            rawBytes = rawBytes.clone();
        }
        @Override
        public byte[] rawBytes() {
            return rawBytes.clone();
        }
    }

    private URI searchUri(URI base, String resourceType, String patientUuid, Instant lowerBound) {
        UriComponentsBuilder query = UriComponentsBuilder.fromUri(base)
                .pathSegment(resourceType);
        if ("Patient".equals(resourceType)) {
            query.queryParam("_id", patientUuid);
        } else {
            query.queryParam("patient", patientUuid);
        }
        return query.queryParam("_lastUpdated", "ge" + lowerBound.toString())
                .queryParam("_count", properties.getOpenmrsFhirPageSize())
                .queryParam("_sort", "_lastUpdated")
                .build().encode().toUri();
    }

    private URI nextPage(Map<String,Object> bundle, URI base) {
        Object rawLinks = bundle.get("link");
        if (rawLinks == null) return null;
        if (!(rawLinks instanceof List<?> links)) {
            throw new IllegalStateException("FHIR Bundle link must be an array when present");
        }
        URI nextPage = null;
        for (int index = 0; index < links.size(); index++) {
            Object rawLink = links.get(index);
            if (!(rawLink instanceof Map<?,?> link)) {
                throw new IllegalStateException("FHIR Bundle contains a malformed link at index " + index);
            }
            Object relation = link.get("relation");
            if ("next".equals(relation)) {
                Object rawUrl = link.get("url");
                if (rawUrl == null || rawUrl.toString().isBlank()) {
                    throw new IllegalStateException("FHIR next link has no URL");
                }
                if (nextPage != null) {
                    throw new IllegalStateException("FHIR Bundle contains multiple next links");
                }
                String nextUrl = rawUrl.toString();
                nextPage = nextUrl.startsWith("?") ? URI.create(base.toString() + nextUrl) : base.resolve(nextUrl);
                requireSameOriginAndPath(base, nextPage);
            }
        }
        return nextPage;
    }

    private void requireSameOriginAndPath(URI base, URI target) {
        int basePort = effectivePort(base);
        int targetPort = effectivePort(target);
        String basePath = base.getPath().endsWith("/") ? base.getPath() : base.getPath() + "/";
        if (!Objects.equals(base.getScheme(), target.getScheme())
                || !Objects.equals(base.getHost(), target.getHost())
                || basePort != targetPort
                || !(target.getPath().equals(base.getPath()) || target.getPath().startsWith(basePath))) {
            throw new IllegalArgumentException("FHIR pagination links must remain under the configured OpenMRS FHIR endpoint");
        }
    }

    private URI fhirBase(String configured) {
        URI uri = URI.create(configured.endsWith("/") ? configured.substring(0, configured.length() - 1) : configured);
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                || !uri.getPath().endsWith("/ws/fhir2/R4")) {
            throw new IllegalArgumentException("FHIR base URL must end in /openmrs/ws/fhir2/R4 and contain no credentials, query or fragment");
        }
        if (properties.getOpenmrsFhirUsername() == null || properties.getOpenmrsFhirUsername().isBlank()
                || properties.getOpenmrsFhirPassword() == null || properties.getOpenmrsFhirPassword().isBlank()) {
            throw new IllegalStateException("OpenMRS FHIR username and password must be configured");
        }
        return uri;
    }

    private int effectivePort(URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
    }

    @SuppressWarnings("unchecked")
    private Map<String,Object> castMap(Map<?,?> value) {
        return (Map<String,Object>) value;
    }
}
