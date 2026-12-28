package org.bwongo.openmrs.sync.persistence.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name="sync_conflict")
public class SyncConflictEntity {
    @Id @Column(name="conflict_id", length=36, columnDefinition="char(36)") private String conflictId;
    @Column(name="event_id", nullable=false, length=36, columnDefinition="char(36)") private String eventId;
    @Column(name="origin_site_id", nullable=false, length=128) private String originSiteId;
    @Column(name="resource_type", nullable=false, length=128) private String resourceType;
    @Column(name="resource_uuid", nullable=false, length=128) private String resourceUuid;
    @Column(name="base_version", length=256) private String baseVersion;
    @Column(nullable=false, columnDefinition="text") private String reason;
    @Column(nullable=false, length=16) private String status;
    @Column(name="created_at", insertable=false, updatable=false) private LocalDateTime createdAt;
    @Column(name="resolved_at") private LocalDateTime resolvedAt;
    protected SyncConflictEntity() {}
}
