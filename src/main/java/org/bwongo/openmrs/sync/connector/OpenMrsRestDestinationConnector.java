package org.bwongo.openmrs.sync.connector;

import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.service.SyncStore.InboxWorkItem;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.util.*;

/**
 * Applies received events through OpenMRS REST Web Services. The adapter deliberately has
 * a strict resource allowlist and never connects to or writes the OpenMRS database.
 */
@Component
public class OpenMrsRestDestinationConnector {
    private static final Map<String,String> RESOURCE_PATHS = Map.of(
            "PATIENT", "patient",
            "PERSON", "person",
            "ENCOUNTER", "encounter",
            "OBS", "obs",
            "OBSERVATION", "obs",
            "LOCATION", "location",
            "ORDER", "order"
    );

    private final SyncProperties properties;
    private final RestClient http;

    public OpenMrsRestDestinationConnector(SyncProperties properties, RestClient.Builder builder) {
        this.properties = properties;
        this.http = builder.build();
    }

    public void apply(InboxWorkItem item) {
        URI base = baseUri();
        String type = item.resourceType().trim().toUpperCase(Locale.ROOT);
        String path = RESOURCE_PATHS.get(type);
        if (path == null || !isAllowed(type)) {
            throw new IllegalArgumentException("Resource type is not enabled for OpenMRS REST apply: " + item.resourceType());
        }
        if (item.resourceUuid() == null || !item.resourceUuid().matches("[A-Za-z0-9-]{1,64}")) {
            throw new IllegalArgumentException("Resource UUID contains unsupported characters");
        }
        URI collection = URI.create(trimSlash(base.toString()) + "/" + path);
        URI resource = URI.create(collection + "/" + item.resourceUuid());

        switch (item.operation().toUpperCase(Locale.ROOT)) {
            case "UPSERT" -> upsert(collection, resource, item);
            case "DELETE", "VOID" -> {
                if (!Set.of("PATIENT", "PERSON", "ENCOUNTER", "OBS", "OBSERVATION").contains(type)) {
                    throw new IllegalArgumentException("Delete/void is not enabled for metadata or this resource type: " + item.resourceType());
                }
                http.delete().uri(resource).headers(this::authenticate).retrieve().toBodilessEntity();
            }
            default -> throw new IllegalArgumentException("Unsupported inbound operation: " + item.operation());
        }
    }

    private void upsert(URI collection, URI resource, InboxWorkItem item) {
        Map<String,Object> body = new LinkedHashMap<>(item.payload());
        Object payloadUuid = body.get("uuid");
        if (payloadUuid != null && !item.resourceUuid().equals(payloadUuid.toString())) {
            throw new IllegalArgumentException("Event resource UUID does not match payload UUID");
        }
        body.keySet().removeAll(Set.of("links", "display", "auditInfo", "resourceVersion", "retired", "voided"));
        body.put("uuid", item.resourceUuid());

        boolean exists;
        try {
            http.get().uri(resource).headers(this::authenticate).accept(MediaType.APPLICATION_JSON)
                    .retrieve().toBodilessEntity();
            exists = true;
        } catch (HttpClientErrorException.NotFound notFound) {
            exists = false;
        }

        if (exists) {
            body.remove("uuid"); // UUID is the target, not an editable field.
            http.post().uri(resource).headers(this::authenticate).contentType(MediaType.APPLICATION_JSON)
                    .body(body).retrieve().toBodilessEntity();
        } else {
            http.post().uri(collection).headers(this::authenticate).contentType(MediaType.APPLICATION_JSON)
                    .body(body).retrieve().toBodilessEntity();
        }
    }

    private boolean isAllowed(String normalizedType) {
        String configured = properties.getOpenmrsRestResourceAllowlist();
        if (configured == null || configured.isBlank()) return false;
        return Arrays.stream(configured.split(",")).map(String::trim)
                .map(value -> value.toUpperCase(Locale.ROOT))
                .anyMatch(value -> value.equals(normalizedType)
                        || (normalizedType.equals("OBSERVATION") && value.equals("OBS"))
                        || (normalizedType.equals("OBS") && value.equals("OBSERVATION")));
    }

    private URI baseUri() {
        String configured = properties.getOpenmrsRestBaseUrl();
        if (configured == null || configured.isBlank()) throw new IllegalStateException("OpenMRS REST base URL is not configured");
        URI uri = URI.create(trimSlash(configured));
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
            throw new IllegalArgumentException("OpenMRS REST base URL must be an absolute HTTP(S) URL without user info, query or fragment");
        }
        if ((properties.getOpenmrsRestUsername() == null || properties.getOpenmrsRestUsername().isBlank())
                || properties.getOpenmrsRestPassword() == null || properties.getOpenmrsRestPassword().isBlank()) {
            throw new IllegalStateException("OpenMRS REST username and password must be configured");
        }
        return uri;
    }

    private void authenticate(org.springframework.http.HttpHeaders headers) {
        headers.setBasicAuth(properties.getOpenmrsRestUsername(), properties.getOpenmrsRestPassword());
    }

    private String trimSlash(String value) {
        while (value.endsWith("/")) value = value.substring(0, value.length() - 1);
        return value;
    }
}