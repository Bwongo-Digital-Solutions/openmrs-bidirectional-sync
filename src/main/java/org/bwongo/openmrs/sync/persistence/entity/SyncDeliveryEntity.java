package org.bwongo.openmrs.sync.persistence.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;

@Entity
@Table(name="sync_delivery")
public class SyncDeliveryEntity {
    @EmbeddedId private SyncDeliveryId id;
    @Column(nullable=false, length=16) private String status;
    @Column(nullable=false) private int attempts;
    @Column(name="last_error", columnDefinition="text") private String lastError;
    @Column(name="next_attempt_at", insertable=false) private LocalDateTime nextAttemptAt;
    @Column(name="updated_at", insertable=false, updatable=false) private LocalDateTime updatedAt;
    protected SyncDeliveryEntity() {}
}
