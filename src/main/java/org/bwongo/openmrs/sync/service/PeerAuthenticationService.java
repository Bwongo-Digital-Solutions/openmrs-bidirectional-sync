package org.bwongo.openmrs.sync.service;

import org.bwongo.openmrs.sync.persistence.entity.SyncPeerEntity;
import org.bwongo.openmrs.sync.persistence.repository.SyncPeerRepository;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Service
public class PeerAuthenticationService {
    private final SyncPeerRepository peers;

    public PeerAuthenticationService(SyncPeerRepository peers) {
        this.peers = peers;
    }

    public boolean authenticate(String originSiteId, String authorization) {
        if (originSiteId == null || authorization == null || !authorization.startsWith("Bearer ")) {
            return false;
        }
        SyncPeerEntity peer = peers.findById(originSiteId).orElse(null);
        if (peer == null || !peer.isEnabled()) return false;
        byte[] expected = peer.getSharedToken().getBytes(StandardCharsets.UTF_8);
        byte[] supplied = authorization.substring(7).getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expected, supplied);
    }
}
