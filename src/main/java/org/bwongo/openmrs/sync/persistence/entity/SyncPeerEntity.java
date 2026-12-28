package org.bwongo.openmrs.sync.persistence.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name = "sync_peer")
public class SyncPeerEntity {
    @Id
    @Column(name = "site_id", length = 128, nullable = false)
    private String siteId;

    @Column(name = "base_url", length = 2048, nullable = false)
    private String baseUrl;

    @Column(name = "shared_token", length = 512, nullable = false)
    private String sharedToken;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "created_at", insertable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", insertable = false, updatable = false)
    private LocalDateTime updatedAt;

    protected SyncPeerEntity() {}

    public SyncPeerEntity(String siteId, String baseUrl, String sharedToken, boolean enabled) {
        this.siteId = siteId;
        this.baseUrl = baseUrl;
        this.sharedToken = sharedToken;
        this.enabled = enabled;
    }

    public String getSiteId() { return siteId; }
    public String getBaseUrl() { return baseUrl; }
    public String getSharedToken() { return sharedToken; }
    public boolean isEnabled() { return enabled; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }

    public void update(String baseUrl, String sharedToken, boolean enabled) {
        this.baseUrl = baseUrl;
        this.sharedToken = sharedToken;
        this.enabled = enabled;
    }
}
