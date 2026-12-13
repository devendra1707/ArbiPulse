package com.sharkdelta.scanner.service;

import com.sharkdelta.scanner.config.ScannerProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Self-ping keep-alive scheduler (every 5 seconds by default) to prevent
 * free-tier PaaS deployments (e.g. Render) from spinning down due to inactivity.
 */
@Service
public class KeepAliveScheduler {

    private static final Logger log = LoggerFactory.getLogger(KeepAliveScheduler.class);
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("hh:mm:ss a", Locale.ENGLISH);

    private final ScannerProperties properties;
    private final HttpClient httpClient;
    private final long startedAtMs = System.currentTimeMillis();

    private final AtomicLong totalPings = new AtomicLong(0);
    private final AtomicLong successPings = new AtomicLong(0);
    private final AtomicInteger lastStatusCode = new AtomicInteger(0);
    private final AtomicLong lastLatencyMs = new AtomicLong(0);
    private final AtomicReference<String> lastPingAt = new AtomicReference<>("PENDING");

    public KeepAliveScheduler(ScannerProperties properties) {
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .build();
    }

    @Scheduled(fixedDelayString = "${scanner.keep-alive.interval-ms:5000}", initialDelay = 6000)
    public void pingSelf() {
        var cfg = properties.keepAlive();
        if (cfg == null || !cfg.enabled()) {
            return;
        }
        String baseUrl = cfg.targetUrl() != null ? cfg.targetUrl().replaceAll("/+$", "") : "http://localhost:8080";
        String pingUrl = baseUrl.endsWith("/ping") ? baseUrl : baseUrl + "/api/v1/scanner/ping";

        totalPings.incrementAndGet();
        long start = System.currentTimeMillis();
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(pingUrl))
                    .timeout(Duration.ofSeconds(2))
                    .header("User-Agent", "SharkDelta-KeepAlive/1.0")
                    .GET()
                    .build();
            HttpResponse<Void> res = httpClient.send(req, HttpResponse.BodyHandlers.discarding());
            lastLatencyMs.set(System.currentTimeMillis() - start);
            lastStatusCode.set(res.statusCode());
            lastPingAt.set(LocalTime.now(appZone()).format(TIME_FMT) + " IST");
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                successPings.incrementAndGet();
            }
        } catch (Exception ex) {
            lastLatencyMs.set(System.currentTimeMillis() - start);
            lastStatusCode.set(0);
            lastPingAt.set(LocalTime.now(appZone()).format(TIME_FMT) + " IST");
            log.debug("Keep-alive ping to {} failed: {}", pingUrl, ex.getMessage());
        }
    }

    private ZoneId appZone() {
        String tz = properties.site() != null && properties.site().timezone() != null
                ? properties.site().timezone()
                : "Asia/Kolkata";
        return ZoneId.of(tz);
    }

    public long getUptimeSeconds() {
        return (System.currentTimeMillis() - startedAtMs) / 1000L;
    }

    public Map<String, Object> getStats() {
        var cfg = properties.keepAlive();
        return Map.of(
                "enabled", cfg != null && cfg.enabled(),
                "intervalMs", cfg != null ? cfg.intervalMs() : 5000L,
                "targetUrl", cfg != null && cfg.targetUrl() != null ? cfg.targetUrl() : "http://localhost:8080",
                "totalPings", totalPings.get(),
                "successPings", successPings.get(),
                "lastStatusCode", lastStatusCode.get(),
                "lastLatencyMs", lastLatencyMs.get(),
                "lastPingAt", lastPingAt.get(),
                "uptimeSeconds", getUptimeSeconds()
        );
    }
}
