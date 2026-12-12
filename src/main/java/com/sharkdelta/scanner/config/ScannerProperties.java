package com.sharkdelta.scanner.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Map;

@ConfigurationProperties(prefix = "scanner")
public record ScannerProperties(
        long refreshIntervalMs,
        int httpConnectTimeoutMs,
        int httpReadTimeoutMs,
        double takerFeeBps,
        SiteConfig site,
        KeepAliveConfig keepAlive,
        Map<String, ExchangeConfig> exchanges
) {
    public record SiteConfig(
            String brandName,
            String tagline,
            String location,
            String supportEmail
    ) {}

    public record KeepAliveConfig(
            boolean enabled,
            long intervalMs,
            String targetUrl
    ) {}

    public record ExchangeConfig(
            String name,
            String url,
            String signupUrl,
            String referralParam,
            String referralCode,
            String apiBase,
            double inrRate,
            boolean enabled
    ) {}
}
