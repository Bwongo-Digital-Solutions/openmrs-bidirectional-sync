package org.bwongo.openmrs.sync.persistence.repository;

import org.bwongo.openmrs.sync.persistence.entity.SyncOutboxEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SyncOutboxRepository extends JpaRepository<SyncOutboxEntity, String> {}
