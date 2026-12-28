package org.bwongo.openmrs.sync.persistence.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name="sync_checkpoint")
public class SyncCheckpointEntity {
    @Id @Column(name="peer_site_id", length=128) private String peerSiteId;
    @Column(name="last_event_at") private LocalDateTime lastEventAt;
    @Column(name="last_event_id", length=36, columnDefinition="char(36)") private String lastEventId;
    @Column(name="updated_at", insertable=false, updatable=false) private LocalDateTime updatedAt;
    protected SyncCheckpointEntity() {}
}
