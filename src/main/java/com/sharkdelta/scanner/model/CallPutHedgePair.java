package com.sharkdelta.scanner.model;

public record CallPutHedgePair(
        String asset,
        String expiry,
        double strike,
        String buyExchange,
        String sellExchange,
        double callBuyAsk,
        double callSellBid,
        double putBuyAsk,
        double putSellBid,
        double combinedCostPerUnit,
        double recommendedUnits,
        double grossProfitUsd,
        double feesAndSlippageUsd,
        double lockedNetProfitUsd,
        double lockedNetProfitInr,
        double roiPct,
        String riskStatus
) {}
