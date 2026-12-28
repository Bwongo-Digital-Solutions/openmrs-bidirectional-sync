package org.bwongo.openmrs.sync.persistence.repository;

import org.bwongo.openmrs.sync.persistence.entity.SyncPeerEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;

public interface SyncPeerRepository extends JpaRepository<SyncPeerEntity, String> {
    List<SyncPeerEntity> findAllByOrderBySiteIdAsc();
}
