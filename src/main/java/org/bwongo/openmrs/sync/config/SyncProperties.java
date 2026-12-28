package org.bwongo.openmrs.sync.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "sync")
public class SyncProperties {
    private String siteId;
    private String adminToken;
    private String adapterToken;
    private String connectorToken;
    private long deliveryIntervalMs = 5000;
    private int maxAttempts = 12;
    private boolean openmrsAtomfeedEnabled;
    private String openmrsAtomfeedConnectorId = "openmrs-atomfeed";
    private String openmrsAtomfeedConnectorToken;
    private String openmrsAtomfeedFeedUrl;
    private String openmrsAtomfeedUsername;
    private String openmrsAtomfeedPassword;
    private long openmrsAtomfeedPollIntervalMs = 15000;
    private boolean openmrsRestApplyEnabled;
    private String openmrsRestBaseUrl;
    private String openmrsRestUsername;
    private String openmrsRestPassword;
    private String openmrsRestResourceAllowlist = "Patient,Person,Encounter,Obs";
    private long openmrsRestApplyIntervalMs = 3000;

    public String getSiteId() { return siteId; }
    public void setSiteId(String value) { siteId = value; }
    public String getAdminToken() { return adminToken; }
    public void setAdminToken(String value) { adminToken = value; }
    public String getAdapterToken() { return adapterToken; }
    public void setAdapterToken(String value) { adapterToken = value; }

    /** New connector credential; falls back to the legacy OpenMRS adapter token during migration. */
    public String getConnectorToken() {
        return connectorToken == null || connectorToken.isBlank() ? adapterToken : connectorToken;
    }
    public void setConnectorToken(String value) { connectorToken = value; }

    public long getDeliveryIntervalMs() { return deliveryIntervalMs; }
    public void setDeliveryIntervalMs(long value) { deliveryIntervalMs = value; }
    public boolean isOpenmrsAtomfeedEnabled() { return openmrsAtomfeedEnabled; }
    public void setOpenmrsAtomfeedEnabled(boolean value) { openmrsAtomfeedEnabled = value; }
    public String getOpenmrsAtomfeedConnectorId() { return openmrsAtomfeedConnectorId; }
    public void setOpenmrsAtomfeedConnectorId(String value) { openmrsAtomfeedConnectorId = value; }
    public String getOpenmrsAtomfeedConnectorToken() { return openmrsAtomfeedConnectorToken; }
    public void setOpenmrsAtomfeedConnectorToken(String value) { openmrsAtomfeedConnectorToken = value; }
    public String getOpenmrsAtomfeedFeedUrl() { return openmrsAtomfeedFeedUrl; }
    public void setOpenmrsAtomfeedFeedUrl(String value) { openmrsAtomfeedFeedUrl = value; }
    public String getOpenmrsAtomfeedUsername() { return openmrsAtomfeedUsername; }
    public void setOpenmrsAtomfeedUsername(String value) { openmrsAtomfeedUsername = value; }
    public String getOpenmrsAtomfeedPassword() { return openmrsAtomfeedPassword; }
    public void setOpenmrsAtomfeedPassword(String value) { openmrsAtomfeedPassword = value; }
    public long getOpenmrsAtomfeedPollIntervalMs() { return openmrsAtomfeedPollIntervalMs; }
    public void setOpenmrsAtomfeedPollIntervalMs(long value) { openmrsAtomfeedPollIntervalMs = value; }

    public boolean isOpenmrsRestApplyEnabled() { return openmrsRestApplyEnabled; }
    public void setOpenmrsRestApplyEnabled(boolean value) { openmrsRestApplyEnabled = value; }
    public String getOpenmrsRestBaseUrl() { return openmrsRestBaseUrl; }
    public void setOpenmrsRestBaseUrl(String value) { openmrsRestBaseUrl = value; }
    public String getOpenmrsRestUsername() { return openmrsRestUsername; }
    public void setOpenmrsRestUsername(String value) { openmrsRestUsername = value; }
    public String getOpenmrsRestPassword() { return openmrsRestPassword; }
    public void setOpenmrsRestPassword(String value) { openmrsRestPassword = value; }
    public String getOpenmrsRestResourceAllowlist() { return openmrsRestResourceAllowlist; }
    public void setOpenmrsRestResourceAllowlist(String value) { openmrsRestResourceAllowlist = value; }
    public long getOpenmrsRestApplyIntervalMs() { return openmrsRestApplyIntervalMs; }
    public void setOpenmrsRestApplyIntervalMs(long value) { openmrsRestApplyIntervalMs = value; }

    public int getMaxAttempts() { return maxAttempts; }
    public void setMaxAttempts(int value) { maxAttempts = value; }
}
