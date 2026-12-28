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
    public int getMaxAttempts() { return maxAttempts; }
    public void setMaxAttempts(int value) { maxAttempts = value; }
}
