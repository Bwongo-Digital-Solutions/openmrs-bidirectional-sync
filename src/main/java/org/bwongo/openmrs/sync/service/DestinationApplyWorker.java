package org.bwongo.openmrs.sync.service;

import org.bwongo.openmrs.sync.connector.OpenMrsRestDestinationConnector;
import org.bwongo.openmrs.sync.service.SyncStore.InboxWorkItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class DestinationApplyWorker {
    private static final Logger log = LoggerFactory.getLogger(DestinationApplyWorker.class);
    private final SyncPropertiesHolder settings;
    private final SyncStore store;
    private final OpenMrsRestDestinationConnector destination;

    public DestinationApplyWorker(org.bwongo.openmrs.sync.config.SyncProperties properties,
                                  SyncStore store, OpenMrsRestDestinationConnector destination) {
        this.settings = new SyncPropertiesHolder(properties.isOpenmrsRestApplyEnabled());
        this.store = store;
        this.destination = destination;
    }

    @Scheduled(fixedDelayString = "${sync.openmrs-rest-apply-interval-ms:3000}")
    public void applyPending() {
        if (!settings.enabled()) return;
        for (int i = 0; i < 20; i++) {
            var claimed = store.claimInboxWork();
            if (claimed.isEmpty()) return;
            InboxWorkItem item = claimed.get();
            try {
                destination.apply(item);
                store.markInboxApplied(item.eventId());
                log.info("Applied inbound {} {} from site {}", item.resourceType(), item.resourceUuid(), item.originSiteId());
            } catch (Exception e) {
                store.markInboxFailed(item, e.getMessage());
                log.warn("OpenMRS REST apply failed for event {} (attempt {}): {}", item.eventId(), item.attempts(), e.toString());
            }
        }
    }

    private record SyncPropertiesHolder(boolean enabled) {}
}