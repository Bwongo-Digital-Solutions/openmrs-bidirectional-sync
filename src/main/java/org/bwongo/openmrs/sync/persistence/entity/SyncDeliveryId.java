package org.bwongo.openmrs.sync.persistence.entity;

import jakarta.persistence.*;
import java.io.Serializable;
import java.util.Objects;

@Embeddable
public class SyncDeliveryId implements Serializable {
    @Column(name="event_id", length=36, columnDefinition="char(36)") private String eventId;
    @Column(name="peer_site_id", length=128) private String peerSiteId;
    protected SyncDeliveryId() {}
    public SyncDeliveryId(String eventId, String peerSiteId) { this.eventId=eventId; this.peerSiteId=peerSiteId; }
    public String getEventId(){return eventId;}
    public String getPeerSiteId(){return peerSiteId;}
    @Override public boolean equals(Object o){if(this==o)return true;if(!(o instanceof SyncDeliveryId that))return false;return Objects.equals(eventId,that.eventId)&&Objects.equals(peerSiteId,that.peerSiteId);}
    @Override public int hashCode(){return Objects.hash(eventId,peerSiteId);}
}
