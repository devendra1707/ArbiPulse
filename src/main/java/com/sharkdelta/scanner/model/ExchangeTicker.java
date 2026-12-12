package com.sharkdelta.scanner.model;

public record ExchangeTicker(
        String asset,
        String marketType,
        String exchangeId,
        String exchangeName,
        String exchangeUrl,
        double spotPrice,
        double bid,
        double ask,
        double spreadPct,
        double change24hPct,
        double volume24hMillions,
        double fundingRatePct,
        String status,
        String updatedAt
) {}
