package org.bwongo.openmrs.sync.connector;

/** A source connector polls an external system and durably submits normalized events to the engine. */
public interface SourceConnector {
    String connectorId();
    void pollOnce();
}
