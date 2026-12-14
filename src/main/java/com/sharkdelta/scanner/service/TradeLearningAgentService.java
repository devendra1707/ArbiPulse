package com.sharkdelta.scanner.service;

import com.sharkdelta.scanner.entity.TradeExecutionRecord;
import com.sharkdelta.scanner.model.OptionQuote;
import com.sharkdelta.scanner.repository.TradeExecutionRepository;
import jakarta.annotation.PostConstruct;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Self-learning quantitative AI agent that analyzes historical closed trades
 * from PostgreSQL to score routes, block losing patterns, and adapt position sizing.
 */
@Service
public class TradeLearningAgentService {

    public record PatternStats(int wins, int losses, double totalPnlUsd, double avgWinUsd, double avgLossUsd) {
        public int totalTrades() {
            return wins + losses;
        }

        public double bayesianWinRate() {
            // Laplace/Bayesian smoothing with prior 1W / 1L so small samples stay balanced
            return (wins + 1.0) / (wins + losses + 2.0);
        }

        public double expectancyUsd() {
            int n = totalTrades();
            return n > 0 ? totalPnlUsd / n : 0.0;
        }
    }

    public record AiDecision(boolean allowed, double multiplier, double confidenceScore, String reason) {}

    private record ModelSnapshot(
            Map<String, PatternStats> assetTypeStats,
            Map<String, PatternStats> routeStats,
            Map<String, PatternStats> bucketStats,
            int totalAnalyzed
    ) {}

    private final TradeExecutionRepository tradeRepo;
    private final AtomicReference<ModelSnapshot> modelRef = new AtomicReference<>(
            new ModelSnapshot(Map.of(), Map.of(), Map.of(), 0)
    );

    public TradeLearningAgentService(TradeExecutionRepository tradeRepo) {
        this.tradeRepo = tradeRepo;
    }

    @PostConstruct
    public void init() {
        retrainFromHistory();
    }

    @Scheduled(fixedDelay = 30000, initialDelay = 10000)
    public void retrainFromHistory() {
        try {
            List<TradeExecutionRecord> history = tradeRepo.findTop200ByStatusOrderByClosedAtDesc("CLOSED");
            Map<String, double[]> assetTypeAcc = new HashMap<>();
            Map<String, double[]> routeAcc = new HashMap<>();
            Map<String, double[]> bucketAcc = new HashMap<>();

            for (TradeExecutionRecord r : history) {
                var pos = r.toModel();
                double pnl = pos.unrealizedPnlUsd();
                accumulate(assetTypeAcc, pos.asset() + "_" + pos.type().name(), pnl);
                accumulate(routeAcc, pos.buyExchange() + "->" + pos.sellExchange(), pnl);
                accumulate(bucketAcc, premiumBucket(pos.entryBuyAsk()), pnl);
            }

            modelRef.set(new ModelSnapshot(
                    toStatsMap(assetTypeAcc),
                    toStatsMap(routeAcc),
                    toStatsMap(bucketAcc),
                    history.size()
            ));
        } catch (Exception ignored) {
        }
    }

    public AiDecision evaluate(OptionQuote q) {
        ModelSnapshot m = modelRef.get();
        String atKey = q.asset() + "_" + q.type().name();
        String routeKey = q.buyOn() + "->" + q.sellOn();
        double buyAsk = MarketScannerService.askForExchange(q, q.buyOn());
        String bucketKey = premiumBucket(buyAsk);

        PatternStats at = m.assetTypeStats().get(atKey);
        PatternStats rt = m.routeStats().get(routeKey);
        PatternStats bk = m.bucketStats().get(bucketKey);

        // Block historically toxic asset+type or route patterns (>= 3 trades, < 30% win rate, net negative)
        if (at != null && at.totalTrades() >= 3 && at.bayesianWinRate() < 0.35 && at.totalPnlUsd() < -0.20) {
            return new AiDecision(false, 0.0, 0.0,
                    "AI-Agent blocked " + atKey + " (" + at.wins() + "W/" + at.losses() + "L, $" + round2(at.totalPnlUsd()) + ")");
        }
        if (rt != null && rt.totalTrades() >= 4 && rt.bayesianWinRate() < 0.30 && rt.totalPnlUsd() < -0.30) {
            return new AiDecision(false, 0.0, 0.0,
                    "AI-Agent blocked route " + routeKey + " (" + rt.wins() + "W/" + rt.losses() + "L)");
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
        // Scale position size between 0.65x (cautious probe) and 1.35x (proven winner)
        double sizeMultiplier = Math.max(0.65, Math.min(1.35, 0.55 + blendedWinRate));
        double confidence = round2(blendedWinRate * 100.0);

        return new AiDecision(true, round2(sizeMultiplier), confidence,
                "AI WinProb " + confidence + "% (" + m.totalAnalyzed() + " trades learned)");
    }

    private static void accumulate(Map<String, double[]> acc, String key, double pnl) {
        // [0]=wins, [1]=losses, [2]=totalPnl, [3]=winSum, [4]=lossSum
        double[] d = acc.computeIfAbsent(key, k -> new double[5]);
        if (pnl >= 0) {
            d[0] += 1;
            d[3] += pnl;
        } else {
            d[1] += 1;
            d[4] += Math.abs(pnl);
        }
        d[2] += pnl;
    }

    private static Map<String, PatternStats> toStatsMap(Map<String, double[]> acc) {
        Map<String, PatternStats> out = new HashMap<>();
        for (var e : acc.entrySet()) {
            double[] d = e.getValue();
            int w = (int) d[0];
            int l = (int) d[1];
            double avgW = w > 0 ? d[3] / w : 0.0;
            double avgL = l > 0 ? d[4] / l : 0.0;
            out.put(e.getKey(), new PatternStats(w, l, round2(d[2]), round2(avgW), round2(avgL)));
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
