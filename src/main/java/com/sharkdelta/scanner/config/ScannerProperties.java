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
        TradingBotConfig tradingBot,
        Map<String, ExchangeConfig> exchanges
) {
    public record SiteConfig(
            String brandName,
            String tagline,
            String location,
            String supportEmail,
            String timezone
    ) {}

    public record KeepAliveConfig(
            boolean enabled,
            long intervalMs,
            String targetUrl
    ) {}

    public record TradingBotConfig(
            String mode,
            boolean enabledOnStartup,
            String adminUsername,
            String adminEmail,
            String adminMobile,
            String adminPassword,
            String jwtSecret,
            long jwtExpirationSeconds,
            double walletBalanceUsd,
            double minNetEdgeUsd,
            double minDiffPct,
            int maxOpenPositions,
            double maxCapitalPerTradeUsd,
            double takeProfitPct,
            double maxLossUsd,
            CredentialsConfig credentials
    ) {}

    public record CredentialsConfig(
            String deltaApiKey,
            String deltaApiSecret,
            String bybitApiKey,
            String bybitApiSecret,
            String sharkApiKey,
            String sharkApiSecret,
            String coinswitchApiKey,
            String coinswitchApiSecret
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
