package org.bwongo.openmrs.sync.api;
import jakarta.validation.Valid;import org.bwongo.openmrs.sync.config.SyncProperties;import org.bwongo.openmrs.sync.model.SyncEvent;import org.bwongo.openmrs.sync.service.SyncStore;import org.springframework.http.*;import org.springframework.web.bind.annotation.*;import java.util.*;
@RestController @RequestMapping("/api/v1") public class SyncController {
 private final SyncStore store;private final SyncProperties props;public SyncController(SyncStore s,SyncProperties p){store=s;props=p;}
 @GetMapping("/site") public Map<String,String> site(){return Map.of("siteId",props.getSiteId());}
 @GetMapping("/peers") public List<Map<String,Object>> peers(){return store.peers();}
 public record PeerRequest(String siteId,String baseUrl,String sharedToken,Boolean enabled){}
 @PostMapping("/peers") public ResponseEntity<Void> peer(@RequestBody PeerRequest p){if(p.siteId()==null||p.baseUrl()==null||p.sharedToken()==null||p.sharedToken().length()<32)return ResponseEntity.badRequest().build();store.addPeer(p.siteId(),p.baseUrl(),p.sharedToken(),p.enabled()==null||p.enabled());return ResponseEntity.noContent().build();}
 @PostMapping("/events") public ResponseEntity<Map<String,Object>> enqueue(@Valid @RequestBody SyncEvent e){if(!props.getSiteId().equals(e.originSiteId()))return ResponseEntity.badRequest().body(Map.of("error","originSiteId must match this site"));boolean b=store.enqueue(e);return ResponseEntity.status(b?202:200).body(Map.of("accepted",b,"eventId",e.eventId()));}
 @PostMapping("/peers/{siteId}/events") public ResponseEntity<Map<String,Object>> receive(@PathVariable String siteId,@Valid @RequestBody SyncEvent e){if(!siteId.equals(e.originSiteId()))return ResponseEntity.badRequest().body(Map.of("error","peer path does not match origin"));boolean b=store.receive(e);return ResponseEntity.status(b?202:200).body(Map.of("stored",b,"eventId",e.eventId()));}
 @GetMapping("/inbox") public List<Map<String,Object>> inbox(@RequestParam(defaultValue="100")int limit){return store.inbox(limit);}
 @GetMapping("/conflicts") public List<Map<String,Object>> conflicts(){return store.conflicts();}
 @GetMapping("/metrics/summary") public Map<String,Object> metrics(){return store.counts();}
}
