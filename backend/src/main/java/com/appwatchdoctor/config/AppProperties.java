package com.appwatchdoctor.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "watchdoctor")
public class AppProperties {
    private String adminUsername = "admin";
    private String adminPassword = "watchdoctor";
    private String ingestKey = "";
    private String jwtSecret = "";
    private String dataDir = "./data";
    private String importDir = "/opt/appwatchdoctor/import";
    private boolean schedulerEnabled = true;

    public String getAdminUsername() { return adminUsername; }
    public void setAdminUsername(String v) { this.adminUsername = v; }
    public String getAdminPassword() { return adminPassword; }
    public void setAdminPassword(String v) { this.adminPassword = v; }
    public String getIngestKey() { return ingestKey; }
    public void setIngestKey(String v) { this.ingestKey = v; }
    public String getJwtSecret() { return jwtSecret; }
    public void setJwtSecret(String v) { this.jwtSecret = v; }
    public String getDataDir() { return dataDir; }
    public void setDataDir(String v) { this.dataDir = v; }
    public String getImportDir() { return importDir; }
    public void setImportDir(String v) { this.importDir = v; }
    public boolean isSchedulerEnabled() { return schedulerEnabled; }
    public void setSchedulerEnabled(boolean v) { this.schedulerEnabled = v; }
}
