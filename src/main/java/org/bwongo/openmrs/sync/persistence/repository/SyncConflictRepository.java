package org.bwongo.openmrs.sync.persistence.repository;

import org.bwongo.openmrs.sync.persistence.entity.SyncConflictEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface SyncConflictRepository extends JpaRepository<SyncConflictEntity, String> {
    List<SyncConflictEntity> findByStatusOrderByCreatedAtAsc(String status);
}
