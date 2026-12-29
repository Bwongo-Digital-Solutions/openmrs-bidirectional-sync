package org.bwongo.openmrs.sync.connector;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.model.SyncEvent;
import org.bwongo.openmrs.sync.service.ConnectorRegistryService;
import org.bwongo.openmrs.sync.service.SyncStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.w3c.dom.*;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * Optional OpenMRS Atomfeed source connector. It reads Atomfeed notifications and fetches
 * canonical resource representations through the OpenMRS REST API. It never accesses the
 * OpenMRS database and never applies inbound clinical data.
 */
@Component
public class OpenMrsAtomFeedConnector implements SourceConnector {
    private static final Logger log = LoggerFactory.getLogger(OpenMrsAtomFeedConnector.class);
    private static final int MAX_ARCHIVE_PAGES = 25;
    private final SyncProperties properties;
    private final ConnectorRegistryService registry;
    private final SyncStore store;
    private final RestClient http;
    private final ObjectMapper json;

    public OpenMrsAtomFeedConnector(SyncProperties properties, ConnectorRegistryService registry,
                                    SyncStore store, RestClient.Builder builder, ObjectMapper json) {
        this.properties = properties;
        this.registry = registry;
        this.store = store;
        this.http = builder.build();
        this.json = json;
    }

    @Override
    public String connectorId() { return properties.getOpenmrsAtomfeedConnectorId(); }

    @Scheduled(fixedDelayString = "${sync.openmrs-atomfeed-poll-interval-ms:15000}")
    @Override
    public void pollOnce() {
        if (!properties.isOpenmrsAtomfeedEnabled()) return;
        String feedUrl = properties.getOpenmrsAtomfeedFeedUrl();
        String token = properties.getOpenmrsAtomfeedConnectorToken();
        if (feedUrl == null || feedUrl.isBlank() || token == null || token.isBlank()) {
            log.error("OpenMRS Atomfeed connector enabled but feed URL or connector token is missing");
            return;
        }
        if (!registry.authenticate(connectorId(), token)) {
            log.error("OpenMRS Atomfeed connector credentials are invalid or connector is disabled: {}", connectorId());
            return;
        }
        try {
            processFeed(feedUrl);
        } catch (Exception e) {
            log.warn("OpenMRS Atomfeed poll failed for {}: {}", connectorId(), e.toString());
        }
    }

    void processFeed(String feedUrl) throws Exception {
        String cursor = registry.sourceCursor(connectorId());
        List<FeedEntry> collected = new ArrayList<>();
        String pageUrl = feedUrl;
        boolean cursorFound = cursor == null || cursor.isBlank();
        for (int page = 0; page < MAX_ARCHIVE_PAGES; page++) {
            FeedPage parsed = readFeed(pageUrl, feedUrl);
            collected.addAll(parsed.entries());
            if (!cursorFound && parsed.entries().stream().anyMatch(e -> e.id().equals(cursor))) {
                cursorFound = true;
                break;
            }
            if (cursorFound) break;
            if (parsed.previousPage() == null || parsed.previousPage().isBlank()) break;
            pageUrl = resolveSameOrigin(feedUrl, parsed.previousPage()).toString();
        }
        if (!cursorFound) {
            log.warn("Atomfeed checkpoint {} is outside the available archive window; refusing to advance", cursor);
            return;
        }

        collected.sort(Comparator.comparing(FeedEntry::updated, Comparator.nullsFirst(Comparator.naturalOrder()))
                .thenComparing(FeedEntry::id));
        boolean afterCursor = cursor == null || cursor.isBlank();
        for (FeedEntry entry : collected) {
            if (!afterCursor) {
                if (entry.id().equals(cursor)) afterCursor = true;
                continue;
            }
            if (entry.id().equals(cursor)) continue;
            submit(entry, feedUrl);
        }
    }

    private void submit(FeedEntry entry, String feedUrl) throws Exception {
        // Reject destructive lifecycle events before fetching the REST resource. The connector
        // currently supports UPSERT only; fetching a voided/deleted resource may fail or return
        // a representation that must never be interpreted as a live UPSERT.
        if (entry.action() != null && Set.of("VOIDED", "DELETED", "RETIRED", "PURGED").contains(entry.action())) {
            throw new IllegalStateException("Atomfeed action " + entry.action()
                    + " is not supported; checkpoint was not advanced");
        }
        if (entry.resourceUrl() == null || entry.resourceUrl().isBlank())
            throw new IllegalStateException("Atomfeed entry has no REST resource link; checkpoint was not advanced");
        URI resourceUri = resolveSameOrigin(feedUrl, entry.resourceUrl());
        String resourceJson = request(resourceUri, MediaType.APPLICATION_JSON);
        Map<String,Object> payload = json.readValue(resourceJson, new TypeReference<Map<String,Object>>() {});
        String resourceUuid = lastPathSegment(resourceUri);
        String resourceType = entry.resourceType();
        if (resourceType == null || resourceType.isBlank()) resourceType = inferResourceType(resourceUri);
        String operation = "UPSERT";
        UUID eventId = UUID.nameUUIDFromBytes(("openmrs-atomfeed:" + entry.id()).getBytes(StandardCharsets.UTF_8));
        SyncEvent event = new SyncEvent(eventId, properties.getSiteId(), resourceType, resourceUuid,
                operation, entry.updated() == null ? null : entry.updated().toString(), payload, List.of());
        boolean accepted = registry.accept(connectorId(), event, entry.id(), store);
        if (accepted) log.info("Accepted OpenMRS {} event for {} ({})", resourceType, resourceUuid, connectorId());
    }

    private FeedPage readFeed(String url, String baseFeedUrl) throws Exception {
        String xml = request(resolveSameOrigin(baseFeedUrl, url), MediaType.APPLICATION_XML);
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        Document document = factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
        Element root = document.getDocumentElement();
        List<FeedEntry> entries = new ArrayList<>();
        NodeList nodes = root.getElementsByTagNameNS("*", "entry");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element entry = (Element) nodes.item(i);
            String id = childText(entry, "id");
            String updatedText = childText(entry, "updated");
            String category = null;
            String action = null;
            NodeList categories = entry.getElementsByTagNameNS("*", "category");
            for (int categoryIndex = 0; categoryIndex < categories.getLength(); categoryIndex++) {
                String term = ((Element) categories.item(categoryIndex)).getAttribute("term");
                String normalizedTerm = term == null ? "" : term.trim().toUpperCase(Locale.ROOT);
                if (Set.of("CREATED", "UPDATED", "VOIDED", "DELETED", "RETIRED", "PURGED", "RESTORED")
                        .contains(normalizedTerm)) {
                    action = normalizedTerm;
                } else if (category == null && !term.isBlank()) {
                    category = term;
                }
            }
            String resourceUrl = childText(entry, "content");
            if (resourceUrl == null || resourceUrl.isBlank()) {
                NodeList links = entry.getElementsByTagNameNS("*", "link");
                if (links.getLength() > 0) resourceUrl = ((Element)links.item(0)).getAttribute("href");
            }
            if (id == null || id.isBlank()) throw new IllegalArgumentException("Atomfeed entry is missing its stable ID");
            Instant updated = null;
            if (updatedText != null && !updatedText.isBlank()) {
                try { updated = OffsetDateTime.parse(updatedText).toInstant(); }
                catch (Exception ignored) { /* entry ID still provides stable idempotency */ }
            }
            entries.add(new FeedEntry(id.trim(), resourceUrl == null ? null : resourceUrl.trim(),
                    normalizeType(category), action, updated));
        }
        String previous = null;
        NodeList links = root.getElementsByTagNameNS("*", "link");
        for (int i = 0; i < links.getLength(); i++) {
            Element link = (Element) links.item(i);
            if ("prev-archive".equals(link.getAttribute("rel")) || "previous".equals(link.getAttribute("rel"))) {
                previous = link.getAttribute("href");
                break;
            }
        }
        return new FeedPage(entries, previous);
    }

    private String request(URI uri, MediaType accept) {
        return http.get().uri(uri).accept(accept)
                .headers(headers -> {
                    String username = properties.getOpenmrsAtomfeedUsername();
                    String password = properties.getOpenmrsAtomfeedPassword();
                    if (username != null && !username.isBlank()) headers.setBasicAuth(username, password == null ? "" : password);
                })
                .retrieve().body(String.class);
    }

    private URI resolveSameOrigin(String baseUrl, String target) {
        URI base = URI.create(baseUrl);
        URI resolved = base.resolve(target);
        if (!("http".equalsIgnoreCase(resolved.getScheme()) || "https".equalsIgnoreCase(resolved.getScheme()))
                || !Objects.equals(base.getScheme(), resolved.getScheme())
                || !Objects.equals(base.getHost(), resolved.getHost())
                || effectivePort(base) != effectivePort(resolved)) {
            throw new IllegalArgumentException("Atomfeed resource links must remain on the configured OpenMRS origin");
        }
        return resolved;
    }

    private int effectivePort(URI uri) {
        return uri.getPort() >= 0 ? uri.getPort() : ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80);
    }

    private String lastPathSegment(URI uri) {
        String path = uri.getPath();
        String value = path.substring(path.lastIndexOf('/') + 1);
        if (value.isBlank()) throw new IllegalArgumentException("OpenMRS REST resource URL has no UUID");
        return value;
    }

    private String inferResourceType(URI uri) {
        String[] parts = uri.getPath().split("/");
        for (int i = 0; i < parts.length - 1; i++) {
            if ("v1".equals(parts[i]) && i + 1 < parts.length - 1) {
                String name = parts[i + 1];
                return normalizeType(name);
            }
        }
        return "OpenMRSResource";
    }

    private String normalizeType(String value) {
        if (value == null || value.isBlank()) return null;
        String normalized = value.trim();
        return Character.toUpperCase(normalized.charAt(0)) + normalized.substring(1);
    }

    private String childText(Element parent, String localName) {
        NodeList nodes = parent.getElementsByTagNameNS("*", localName);
        return nodes.getLength() == 0 ? null : nodes.item(0).getTextContent();
    }

    record FeedEntry(String id, String resourceUrl, String resourceType, String action, Instant updated) {}
    record FeedPage(List<FeedEntry> entries, String previousPage) {}
}
