package org.bwongo.openmrs.sync.persistence.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.LocalDateTime;
import java.util.Map;

@Entity
@Table(name="sync_inbox")
public class SyncInboxEntity {
    @Id @Column(name="event_id", length=36, columnDefinition="char(36)") private String eventId;
    @Column(name="origin_site_id", nullable=false, length=128) private String originSiteId;
    @Column(name="resource_type", nullable=false, length=128) private String resourceType;
    @Column(name="resource_uuid", nullable=false, length=128) private String resourceUuid;
    @Column(nullable=false, length=16) private String operation;
    @Column(name="base_version", length=256) private String baseVersion;
    @JdbcTypeCode(SqlTypes.JSON) @Column(nullable=false, columnDefinition="json") private Map<String,Object> payload;
    @Column(name="received_at", insertable=false, updatable=false) private LocalDateTime receivedAt;
    @Column(name="processing_status", nullable=false, length=16) private String processingStatus;
    protected SyncInboxEntity() {}
}
