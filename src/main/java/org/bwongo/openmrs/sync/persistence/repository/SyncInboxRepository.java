package org.bwongo.openmrs.sync.persistence.repository;

import org.bwongo.openmrs.sync.persistence.entity.SyncInboxEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SyncInboxRepository extends JpaRepository<SyncInboxEntity, String> {}
