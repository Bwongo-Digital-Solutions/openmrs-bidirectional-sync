An immutable event is identified by eventId (UUID). Required fields: originSiteId, resourceType, resourceUuid, operation (UPSERT, DELETE, VOID). baseVersion is an adapter-supplied revision when available. payload is an API resource representation, never a database row. visitedSites records the forwarding path.

The receiver persists the event before acknowledging it and deduplicates by eventId. This prototype does not apply events to OpenMRS. A resource adapter must validate, check versions, preserve audit attribution and apply through supported OpenMRS APIs.

Conflict detection is currently heuristic: a remote event is flagged if this site recently emitted a local event for the same resource. It is not vector-clock or field-level conflict resolution. All such records require manual review.
