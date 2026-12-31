package org.bwongo.openmrs.sync.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "sync")
public class SyncProperties {
    private String siteId, adminToken, adapterToken, connectorToken;
    private long deliveryIntervalMs = 5000;
    private int maxAttempts = 12;
    private boolean openmrsAtomfeedEnabled, openmrsFhirEnabled, openmrsFhirBundleTransferEnabled, openmrsRestApplyEnabled;
    private String openmrsAtomfeedConnectorId = "openmrs-atomfeed", openmrsAtomfeedConnectorToken;
    private String openmrsAtomfeedFeedUrl, openmrsAtomfeedUsername, openmrsAtomfeedPassword;
    private long openmrsAtomfeedPollIntervalMs = 15000;
    private String openmrsFhirConnectorId = "openmrs-fhir", openmrsFhirConnectorToken;
    private String openmrsFhirBaseUrl, openmrsFhirUsername, openmrsFhirPassword;
    private String openmrsFhirResources = "Patient,Encounter,Observation";
    private String openmrsFhirPatientUuids;
    private long openmrsFhirPollIntervalMs = 30000, openmrsFhirOverlapSeconds = 120, openmrsFhirSafetyLagSeconds = 30;
    private int openmrsFhirPageSize = 100, openmrsFhirInitialLookbackDays = 30;
    private String openmrsRestBaseUrl, openmrsRestUsername, openmrsRestPassword;
    private String openmrsRestResourceAllowlist = "Patient,Person,Encounter,Obs";
    private long openmrsRestApplyIntervalMs = 3000;

    public String getSiteId() { return siteId; } public void setSiteId(String v) { siteId=v; }
    public String getAdminToken() { return adminToken; } public void setAdminToken(String v) { adminToken=v; }
    public String getAdapterToken() { return adapterToken; } public void setAdapterToken(String v) { adapterToken=v; }
    public String getConnectorToken() { return connectorToken == null || connectorToken.isBlank() ? adapterToken : connectorToken; }
    public void setConnectorToken(String v) { connectorToken=v; }
    public long getDeliveryIntervalMs() { return deliveryIntervalMs; } public void setDeliveryIntervalMs(long v) { deliveryIntervalMs=v; }
    public int getMaxAttempts() { return maxAttempts; } public void setMaxAttempts(int v) { maxAttempts=v; }

    public boolean isOpenmrsAtomfeedEnabled() { return openmrsAtomfeedEnabled; } public void setOpenmrsAtomfeedEnabled(boolean v) { openmrsAtomfeedEnabled=v; }
    public String getOpenmrsAtomfeedConnectorId() { return openmrsAtomfeedConnectorId; } public void setOpenmrsAtomfeedConnectorId(String v) { openmrsAtomfeedConnectorId=v; }
    public String getOpenmrsAtomfeedConnectorToken() { return openmrsAtomfeedConnectorToken; } public void setOpenmrsAtomfeedConnectorToken(String v) { openmrsAtomfeedConnectorToken=v; }
    public String getOpenmrsAtomfeedFeedUrl() { return openmrsAtomfeedFeedUrl; } public void setOpenmrsAtomfeedFeedUrl(String v) { openmrsAtomfeedFeedUrl=v; }
    public String getOpenmrsAtomfeedUsername() { return openmrsAtomfeedUsername; } public void setOpenmrsAtomfeedUsername(String v) { openmrsAtomfeedUsername=v; }
    public String getOpenmrsAtomfeedPassword() { return openmrsAtomfeedPassword; } public void setOpenmrsAtomfeedPassword(String v) { openmrsAtomfeedPassword=v; }
    public long getOpenmrsAtomfeedPollIntervalMs() { return openmrsAtomfeedPollIntervalMs; } public void setOpenmrsAtomfeedPollIntervalMs(long v) { openmrsAtomfeedPollIntervalMs=v; }

    public boolean isOpenmrsFhirEnabled() { return openmrsFhirEnabled; } public void setOpenmrsFhirEnabled(boolean v) { openmrsFhirEnabled=v; }
    public boolean isOpenmrsFhirBundleTransferEnabled() { return openmrsFhirBundleTransferEnabled; } public void setOpenmrsFhirBundleTransferEnabled(boolean v) { openmrsFhirBundleTransferEnabled=v; }
    public String getOpenmrsFhirConnectorId() { return openmrsFhirConnectorId; } public void setOpenmrsFhirConnectorId(String v) { openmrsFhirConnectorId=v; }
    public String getOpenmrsFhirConnectorToken() { return openmrsFhirConnectorToken; } public void setOpenmrsFhirConnectorToken(String v) { openmrsFhirConnectorToken=v; }
    public String getOpenmrsFhirBaseUrl() { return openmrsFhirBaseUrl; } public void setOpenmrsFhirBaseUrl(String v) { openmrsFhirBaseUrl=v; }
    public String getOpenmrsFhirUsername() { return openmrsFhirUsername; } public void setOpenmrsFhirUsername(String v) { openmrsFhirUsername=v; }
    public String getOpenmrsFhirPassword() { return openmrsFhirPassword; } public void setOpenmrsFhirPassword(String v) { openmrsFhirPassword=v; }
    public String getOpenmrsFhirResources() { return openmrsFhirResources; } public void setOpenmrsFhirResources(String v) { openmrsFhirResources=v; }
    public String getOpenmrsFhirPatientUuids() { return openmrsFhirPatientUuids; } public void setOpenmrsFhirPatientUuids(String v) { openmrsFhirPatientUuids=v; }
    public long getOpenmrsFhirPollIntervalMs() { return openmrsFhirPollIntervalMs; } public void setOpenmrsFhirPollIntervalMs(long v) { openmrsFhirPollIntervalMs=v; }
    public int getOpenmrsFhirPageSize() { return openmrsFhirPageSize; } public void setOpenmrsFhirPageSize(int v) { openmrsFhirPageSize=v; }
    public int getOpenmrsFhirInitialLookbackDays() { return openmrsFhirInitialLookbackDays; } public void setOpenmrsFhirInitialLookbackDays(int v) { openmrsFhirInitialLookbackDays=v; }
    public long getOpenmrsFhirOverlapSeconds() { return openmrsFhirOverlapSeconds; } public void setOpenmrsFhirOverlapSeconds(long v) { openmrsFhirOverlapSeconds=v; }
    public long getOpenmrsFhirSafetyLagSeconds() { return openmrsFhirSafetyLagSeconds; } public void setOpenmrsFhirSafetyLagSeconds(long v) { openmrsFhirSafetyLagSeconds=v; }

    public boolean isOpenmrsRestApplyEnabled() { return openmrsRestApplyEnabled; } public void setOpenmrsRestApplyEnabled(boolean v) { openmrsRestApplyEnabled=v; }
    public String getOpenmrsRestBaseUrl() { return openmrsRestBaseUrl; } public void setOpenmrsRestBaseUrl(String v) { openmrsRestBaseUrl=v; }
    public String getOpenmrsRestUsername() { return openmrsRestUsername; } public void setOpenmrsRestUsername(String v) { openmrsRestUsername=v; }
    public String getOpenmrsRestPassword() { return openmrsRestPassword; } public void setOpenmrsRestPassword(String v) { openmrsRestPassword=v; }
    public String getOpenmrsRestResourceAllowlist() { return openmrsRestResourceAllowlist; } public void setOpenmrsRestResourceAllowlist(String v) { openmrsRestResourceAllowlist=v; }
    public long getOpenmrsRestApplyIntervalMs() { return openmrsRestApplyIntervalMs; } public void setOpenmrsRestApplyIntervalMs(long v) { openmrsRestApplyIntervalMs=v; }
}
