package com.sharkdelta.scanner.model;

public record ExchangeLinkInfo(
        String id,
        String name,
        String url,
        String signupUrl,
        String referralCode,
        String status,
        long latencyMs,
        int totalContracts,
        String dataMode
) {}
