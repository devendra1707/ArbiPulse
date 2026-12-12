package com.sharkdelta.scanner.model;

public record ExchangeQuantityPlan(
        String asset,
        String exchangeName,
        double inrRate,
        double unitPriceUsd,
        double unitPriceInr,
        double priceDiffVsDeltaPct,
        double allocatedCapitalUsd,
        double allocatedCapitalInr,
        double recommendedQty,
        int deltaLotsEquivalent,
        String role
) {}
