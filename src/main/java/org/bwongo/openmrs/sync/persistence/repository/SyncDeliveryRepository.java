package org.bwongo.openmrs.sync.persistence.repository;

import org.bwongo.openmrs.sync.persistence.entity.SyncDeliveryEntity;
import org.bwongo.openmrs.sync.persistence.entity.SyncDeliveryId;
import org.springframework.data.jpa.repository.JpaRepository;

public interface SyncDeliveryRepository extends JpaRepository<SyncDeliveryEntity, SyncDeliveryId> {}
