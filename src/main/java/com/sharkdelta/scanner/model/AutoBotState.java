package com.sharkdelta.scanner.model;

import java.util.List;
import java.util.Map;

public record AutoBotState(
        boolean active,
        String mode,
        double walletBalanceUsd,
        double walletBalanceInr,
        double minNetEdgeUsd,
        double minDiffPct,
        int maxOpenPositions,
        double maxCapitalPerTradeUsd,
        double takeProfitPct,
        double maxLossUsd,
        double totalGrossProfitUsd,
        double totalGrossProfitInr,
        double totalGrossLossUsd,
        double totalGrossLossInr,
        double totalRealizedPnlUsd,
        double totalRealizedPnlInr,
        double winRatePct,
        int winCount,
        int lossCount,
        int lossCooldownCount,
        double effectiveMinDiffPct,
        Map<String, Boolean> apiKeysConfigured,
        List<AutoTradePosition> openPositions,
        List<AutoTradePosition> closedPositions,
        List<String> activityLog,
        String lastActionMessage
) {}
