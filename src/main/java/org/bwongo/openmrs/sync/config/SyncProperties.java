package org.bwongo.openmrs.sync.config;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;
@Configuration
@ConfigurationProperties(prefix="sync")
public class SyncProperties {
 private String siteId; private String adminToken; private String adapterToken; private long deliveryIntervalMs=5000; private int maxAttempts=12;
 public String getSiteId(){return siteId;} public void setSiteId(String v){siteId=v;}
 public String getAdminToken(){return adminToken;} public void setAdminToken(String v){adminToken=v;}
 public String getAdapterToken(){return adapterToken;} public void setAdapterToken(String v){adapterToken=v;}
 public long getDeliveryIntervalMs(){return deliveryIntervalMs;} public void setDeliveryIntervalMs(long v){deliveryIntervalMs=v;}
 public int getMaxAttempts(){return maxAttempts;} public void setMaxAttempts(int v){maxAttempts=v;}
}
