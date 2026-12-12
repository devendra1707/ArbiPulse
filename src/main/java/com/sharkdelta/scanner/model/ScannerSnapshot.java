package com.sharkdelta.scanner.model;

import java.util.List;
import java.util.Map;

public record ScannerSnapshot(
        List<OptionQuote> quotes,
        List<ExchangeTicker> exchangeTickers,
        List<ExchangeLinkInfo> exchanges,
        List<CallPutHedgePair> hedgePairs,
        List<ExchangeQuantityPlan> quantityPlans,
        InrRatesInfo inrRates,
        double capitalUsd,
        int matchedContracts,
        int dearerCount,
        double bestNetEdge,
        List<String> expiries,
        Map<String, Integer> contractCounts,
        String updatedAtDisplay,
        long updatedEpochMs,
        int refreshIntervalSec,
        String sourceMode
) {}
