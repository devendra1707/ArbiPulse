package com.sharkdelta.scanner.service;

import com.sharkdelta.scanner.entity.TradeExecutionRecord;
import com.sharkdelta.scanner.model.OptionQuote;
import com.sharkdelta.scanner.repository.TradeExecutionRepository;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;



/**
 * Per-user self-learning quantitative AI agent that analyzes each operator's own
 * recent closed trades from PostgreSQL to score routes and adapt position sizing.
 */
@Service
public class TradeLearningAgentService {

    public record PatternStats(int wins, int losses, double totalPnlUsd) {
        public int totalTrades() {
            return wins + losses;
        }

        public double bayesianWinRate() {
            return (wins + 1.0) / (wins + losses + 2.0);
        }
    }

    public record AiDecision(boolean allowed, double multiplier, double confidenceScore, String reason) {}

    private record UserModelSnapshot(
            Map<String, PatternStats> assetTypeStats,
            Map<String, PatternStats> routeStats,
            Map<String, PatternStats> bucketStats,
            int totalAnalyzed,
            long updatedAtMs
    ) {}

    private final TradeExecutionRepository tradeRepo;
    private final Map<String, UserModelSnapshot> userModels = new ConcurrentHashMap<>();

    public TradeLearningAgentService(TradeExecutionRepository tradeRepo) {
        this.tradeRepo = tradeRepo;
    }

    public void retrainForUser(String username) {
        if (username == null || username.isBlank()) return;
        String key = username.toLowerCase();
        try {
            List<TradeExecutionRecord> history =
                    tradeRepo.findTop50ByOperatorUsernameIgnoreCaseAndStatusOrderByClosedAtDesc(username, "CLOSED");
            Map<String, double[]> assetTypeAcc = new HashMap<>();
            Map<String, double[]> routeAcc = new HashMap<>();
            Map<String, double[]> bucketAcc = new HashMap<>();

            // Use most recent 30 closed trades so old regimes decay naturally
            int limit = Math.min(30, history.size());
            for (int i = 0; i < limit; i++) {
                var pos = history.get(i).toModel();
                double pnl = pos.unrealizedPnlUsd();
                accumulate(assetTypeAcc, pos.asset() + "_" + pos.type().name(), pnl);
                accumulate(routeAcc, pos.buyExchange() + "->" + pos.sellExchange(), pnl);
                accumulate(bucketAcc, premiumBucket(pos.entryBuyAsk()), pnl);
            }

            userModels.put(key, new UserModelSnapshot(
                    toStatsMap(assetTypeAcc),
                    toStatsMap(routeAcc),
                    toStatsMap(bucketAcc),
                    limit,
                    System.currentTimeMillis()
            ));
        } catch (Exception ignored) {
        }
    }

    public AiDecision evaluate(String username, OptionQuote q) {
        String key = username != null ? username.toLowerCase() : "admin";
        UserModelSnapshot m = userModels.get(key);
        if (m == null || (System.currentTimeMillis() - m.updatedAtMs()) > 30_000L) {
            retrainForUser(key);
            m = userModels.get(key);
        }
        if (m == null || m.totalAnalyzed() == 0) {
            return new AiDecision(true, 1.0, 55.0, "AI Fresh Model (learning from your trades)");
        }

        String atKey = q.asset() + "_" + q.type().name();
        String routeKey = q.buyOn() + "->" + q.sellOn();
        double buyAsk = MarketScannerService.askForExchange(q, q.buyOn());
        String bucketKey = premiumBucket(buyAsk);

        PatternStats at = m.assetTypeStats().get(atKey);
        PatternStats rt = m.routeStats().get(routeKey);
        PatternStats bk = m.bucketStats().get(bucketKey);

        // Soft-throttle weak patterns instead of permanent deadlock: only block if high-loss AND low edge
        boolean weakAssetType = at != null && at.totalTrades() >= 4 && at.bayesianWinRate() < 0.30 && at.totalPnlUsd() < -0.50;
        if (weakAssetType && q.diffPct() < 12.0) {
            return new AiDecision(false, 0.0, 0.0,
                    "AI-Agent skipped weak " + atKey + " (" + at.wins() + "W/" + at.losses() + "L)");
        }

        double winPrior = 0.50;
        double weightSum = 0.0;
        double weightedWin = 0.0;

        if (at != null && at.totalTrades() > 0) {
            weightedWin += at.bayesianWinRate() * 1.5;
            weightSum += 1.5;
        }
        if (rt != null && rt.totalTrades() > 0) {
            weightedWin += rt.bayesianWinRate() * 1.2;
            weightSum += 1.2;
        }
        if (bk != null && bk.totalTrades() > 0) {
            weightedWin += bk.bayesianWinRate() * 0.8;
            weightSum += 0.8;
        }

        double blendedWinRate = weightSum > 0 ? (weightedWin / weightSum) : winPrior;
        double sizeMultiplier = Math.max(0.65, Math.min(1.35, 0.55 + blendedWinRate));
        double confidence = round2(blendedWinRate * 100.0);

        return new AiDecision(true, round2(sizeMultiplier), confidence,
                "AI WinProb " + confidence + "% (" + m.totalAnalyzed() + " trades learned)");
    }

    private static void accumulate(Map<String, double[]> acc, String key, double pnl) {
        double[] d = acc.computeIfAbsent(key, k -> new double[3]);
        if (pnl >= 0) d[0] += 1;
        else d[1] += 1;
        d[2] += pnl;
    }

    private static Map<String, PatternStats> toStatsMap(Map<String, double[]> acc) {
        Map<String, PatternStats> out = new HashMap<>();
        for (var e : acc.entrySet()) {
            double[] d = e.getValue();
            out.put(e.getKey(), new PatternStats((int) d[0], (int) d[1], round2(d[2])));
        }
        return out;
    }

    private static String premiumBucket(double price) {
        if (price <= 25.0) return "LOW_PREM";
        if (price <= 200.0) return "MID_PREM";
        return "HIGH_PREM";
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
