package com.sharkdelta.scanner.model;

public record AutoTradePosition(
        String id,
        String mode,
        String asset,
        String expiry,
        double strike,
        OptionType type,
        String buyExchange,
        String sellExchange,
        double qty,
        double entryBuyAsk,
        double entrySellBid,
        double entryCostUsd,
        double entryNetEdgeUsd,
        double targetProfitUsd,
        double currentSpreadUsd,
        double unrealizedPnlUsd,
        double unrealizedPnlInr,
        String status,
        String closeReason,
        String openedAt,
        String closedAt
) {}
