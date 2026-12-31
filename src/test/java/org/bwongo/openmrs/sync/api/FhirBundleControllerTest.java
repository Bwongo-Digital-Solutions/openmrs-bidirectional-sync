package org.bwongo.openmrs.sync.api;

import org.bwongo.openmrs.sync.config.SyncProperties;
import org.bwongo.openmrs.sync.service.FhirBundleStore;
import org.bwongo.openmrs.sync.service.PeerAuthenticationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FhirBundleControllerTest {
    private FhirBundleStore bundles;
    private PeerAuthenticationService authentication;
    private FhirBundleController controller;
    private SyncProperties properties;

    @BeforeEach
    void setUp() {
        bundles = mock(FhirBundleStore.class);
        authentication = mock(PeerAuthenticationService.class);
        properties = new SyncProperties();
        properties.setOpenmrsFhirBundleTransferEnabled(true);
        controller = new FhirBundleController(bundles, authentication, properties);
    }

    @Test
    void hidesBundleReceiverWhenTransportIsDisabled() {
        properties.setOpenmrsFhirBundleTransferEnabled(false);

        var response = controller.receive("relay-b", "Bearer peer-token",
                "bundle-id", "origin-a", "openmrs-fhir", "Patient",
                "11111111-1111-4111-8111-111111111111", "1",
                "origin-a,relay-b", "a".repeat(64), new byte[] { 0x7b, 0x7d });

        assertThat(response.getStatusCode().value()).isEqualTo(404);
        verifyNoInteractions(authentication, bundles);
    }

    @Test
    void authenticatesImmediateSenderAndPassesOriginalBodyBytesAndMetadata() {
        byte[] payload = new byte[] { 0x7b, (byte) 0xff, 0x00, 0x7d };
        when(authentication.authenticate("relay-b", "Bearer peer-token")).thenReturn(true);
        when(bundles.receive(eq("relay-b"), any(FhirBundleStore.BundleMetadata.class), same(payload)))
                .thenReturn(new FhirBundleStore.BundleReceipt("bundle-id", "a".repeat(64), true, 2));

        var response = controller.receive("relay-b", "Bearer peer-token",
                "bundle-id", "origin-a", "openmrs-fhir", "Patient",
                "11111111-1111-4111-8111-111111111111", "3",
                "origin-a,relay-b", "a".repeat(64), payload);

        assertThat(response.getStatusCode().value()).isEqualTo(202);
        verify(authentication).authenticate("relay-b", "Bearer peer-token");
        var captor = org.mockito.ArgumentCaptor.forClass(FhirBundleStore.BundleMetadata.class);
        verify(bundles).receive(eq("relay-b"), captor.capture(), same(payload));
        assertThat(captor.getValue().originSiteId()).isEqualTo("origin-a");
        assertThat(captor.getValue().visitedSites()).containsExactly("origin-a", "relay-b");
        assertThat(captor.getValue().pageSequence()).isEqualTo(3);
    }

    @Test
    void rejectsUnauthenticatedImmediateSenderBeforeStoringPayload() {
        when(authentication.authenticate("relay-b", "Bearer wrong")).thenReturn(false);
        var response = controller.receive("relay-b", "Bearer wrong",
                "bundle-id", "origin-a", "openmrs-fhir", "Patient",
                "11111111-1111-4111-8111-111111111111", "1",
                "origin-a,relay-b", "a".repeat(64), new byte[] { 0x7b, 0x7d });

        assertThat(response.getStatusCode().value()).isEqualTo(401);
        verifyNoInteractions(bundles);
    }

    @Test
    void rejectsInvalidPageSequenceBeforeStore() {
        when(authentication.authenticate("relay-b", "Bearer peer-token")).thenReturn(true);
        var response = controller.receive("relay-b", "Bearer peer-token",
                "bundle-id", "origin-a", "openmrs-fhir", "Patient",
                "11111111-1111-4111-8111-111111111111", "not-a-number",
                "origin-a,relay-b", "a".repeat(64), new byte[] { 0x7b, 0x7d });

        assertThat(response.getStatusCode().value()).isEqualTo(400);
        verifyNoInteractions(bundles);
    }
}
