package org.bwongo.openmrs.sync.model;
import jakarta.validation.constraints.*;import java.util.*;
public record SyncEvent(@NotNull UUID eventId,@NotBlank String originSiteId,@NotBlank String resourceType,@NotBlank String resourceUuid,@NotBlank String operation,String baseVersion,@NotNull Map<String,Object> payload,List<String> visitedSites){
 public SyncEvent{if(eventId==null)eventId=UUID.randomUUID();if(visitedSites==null)visitedSites=List.of();if(payload==null)payload=Map.of();if(!Set.of("UPSERT","DELETE","VOID").contains(operation))throw new IllegalArgumentException("Unsupported operation");}
}
