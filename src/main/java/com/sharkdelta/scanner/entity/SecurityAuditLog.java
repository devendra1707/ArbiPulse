package com.sharkdelta.scanner.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "security_audit_logs")
public class SecurityAuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String username;

    @Column(nullable = false, length = 40)
    private String eventType;

    @Column(nullable = false, length = 64)
    private String ipAddress;

    @Column(nullable = false, length = 120)
    private String location = "Unknown";

    @Column(nullable = false, length = 200)
    private String userAgent;

    @Column(nullable = false, length = 400)
    private String details;

    @Column(nullable = false, length = 48)
    private String timestampIst;

    @Column(nullable = false)
    private long createdEpochMs;

    public SecurityAuditLog() {}

    public SecurityAuditLog(
            String username, String eventType, String ipAddress, String location,
            String userAgent, String details, String timestampIst, long createdEpochMs
    ) {
        this.username = username;
        this.eventType = eventType;
        this.ipAddress = ipAddress;
        this.location = location;
        this.userAgent = userAgent;
        this.details = details;
        this.timestampIst = timestampIst;
        this.createdEpochMs = createdEpochMs;
    }

    public Long getId() { return id; }
    public String getUsername() { return username; }
    public String getEventType() { return eventType; }
    public String getIpAddress() { return ipAddress; }
    public String getLocation() { return location; }
    public String getUserAgent() { return userAgent; }
    public String getDetails() { return details; }
    public String getTimestampIst() { return timestampIst; }
    public long getCreatedEpochMs() { return createdEpochMs; }
}
