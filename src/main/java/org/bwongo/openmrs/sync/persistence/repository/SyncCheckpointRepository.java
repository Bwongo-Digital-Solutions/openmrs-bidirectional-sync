package org.bwongo.openmrs.sync.persistence.repository;

import org.bwongo.openmrs.sync.persistence.entity.SyncCheckpointEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SyncCheckpointRepository extends JpaRepository<SyncCheckpointEntity, String> {}
