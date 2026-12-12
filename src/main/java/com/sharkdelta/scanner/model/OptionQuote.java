package com.sharkdelta.scanner.model;

public record OptionQuote(
        String asset,
        String expiry,
        double strike,
        OptionType type,
        double deltaBid,
        double deltaAsk,
        double bybitBid,
        double bybitAsk,
        double sharkBid,
        double sharkAsk,
        double coinswitchBid,
        double coinswitchAsk,
        String buyOn,
        String sellOn,
        double diffUsd,
        double diffPct,
        double netEdge,
        double netEdgeInr,
        double recommendedQty,
        double deltaAskSize,
        double bybitBidSize,
        double safeFillQty,
        String riskStatus
) {}
