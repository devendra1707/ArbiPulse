package com.sharkdelta.scanner.service;

import com.sharkdelta.scanner.config.ScannerProperties;
import com.sharkdelta.scanner.entity.BotUserStateEntity;
import com.sharkdelta.scanner.entity.TradeExecutionRecord;
import com.sharkdelta.scanner.model.AutoBotState;
import com.sharkdelta.scanner.model.AutoTradePosition;
import com.sharkdelta.scanner.model.OptionQuote;
import com.sharkdelta.scanner.model.ScannerSnapshot;
import com.sharkdelta.scanner.repository.BotUserStateRepository;
import com.sharkdelta.scanner.repository.TradeExecutionRepository;
import jakarta.annotation.PostConstruct;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Multi-tenant automated cross-exchange arbitrage execution & profit-booking engine.
 * Every authenticated operator has strictly isolated wallet, config, open/closed trades,
 * activity log, and adaptive Loss-Shield.
 */
@Service
public class AutoTradeBotService {

    private static final DateTimeFormatter TS_FMT =
            DateTimeFormatter.ofPattern("dd MMM, hh:mm:ss a 'IST'", Locale.ENGLISH);

    private final MarketScannerService scannerService;
    private final ExchangeOrderClient orderClient;
    private final TradeExecutionRepository tradeRepo;
    private final BotUserStateRepository userStateRepo;
    private final TradeLearningAgentService learningAgent;
    private final ScannerProperties properties;
    private final double takerFeeBps;

    private final Map<String, UserBotContext> userContexts = new ConcurrentHashMap<>();

    private static class UserBotContext {
        final String username;
        final AtomicBoolean active = new AtomicBoolean(false);
        final AtomicReference<String> mode = new AtomicReference<>("PAPER");
        final AtomicReference<String> lastActionMessage = new AtomicReference<>("Bot idle (Paper Mode ready)");

        volatile double walletBalanceUsd;
        volatile double minNetEdgeUsd;
        volatile double minDiffPct;
        volatile int maxOpenPositions;
        volatile double maxCapitalPerTradeUsd;
        volatile double takeProfitPct;
        volatile double maxLossUsd;
        volatile double adaptiveDiffPenaltyPct = 0.0;

        final Map<String, AutoTradePosition> openPositions = new ConcurrentHashMap<>();
        final List<AutoTradePosition> closedPositions = new CopyOnWriteArrayList<>();
        final List<String> activityLog = new CopyOnWriteArrayList<>();
        final Map<String, Long> lossCooldownUntilMs = new ConcurrentHashMap<>();
        final Map<String, Double> peakPnlMap = new ConcurrentHashMap<>();

        UserBotContext(String username, ScannerProperties.TradingBotConfig cfg) {
            this.username = username;
            this.mode.set(cfg != null && "LIVE".equalsIgnoreCase(cfg.mode()) ? "LIVE" : "PAPER");
            this.walletBalanceUsd = cfg != null && cfg.walletBalanceUsd() > 0 ? cfg.walletBalanceUsd() : 5.0;
            this.minNetEdgeUsd = cfg != null ? cfg.minNetEdgeUsd() : 0.25;
            this.minDiffPct = cfg != null ? cfg.minDiffPct() : 5.0;
            this.maxOpenPositions = cfg != null ? cfg.maxOpenPositions() : 3;
            this.maxCapitalPerTradeUsd = cfg != null && cfg.maxCapitalPerTradeUsd() > 0 ? cfg.maxCapitalPerTradeUsd() : 5.0;
            this.takeProfitPct = cfg != null ? cfg.takeProfitPct() : 45.0;
            this.maxLossUsd = cfg != null ? cfg.maxLossUsd() : 1.50;
        }
    }

    public AutoTradeBotService(
            MarketScannerService scannerService,
            ExchangeOrderClient orderClient,
            TradeExecutionRepository tradeRepo,
            BotUserStateRepository userStateRepo,
            TradeLearningAgentService learningAgent,
            ScannerProperties properties
    ) {
        this.scannerService = scannerService;
        this.orderClient = orderClient;
        this.tradeRepo = tradeRepo;
        this.userStateRepo = userStateRepo;
        this.learningAgent = learningAgent;
        this.properties = properties;
        this.takerFeeBps = properties.takerFeeBps() > 0 ? properties.takerFeeBps() : 5.0;
    }

    @PostConstruct
    public void loadPersistedTrades() {
        // Restore every operator's persisted bot state (active/stopped, wallet, config, open/closed trades)
        for (BotUserStateEntity saved : userStateRepo.findAll()) {
            UserBotContext ctx = getOrCreateContext(saved.getUsername());
            ctx.active.set(saved.isActive());
            ctx.mode.set(saved.getMode());
            ctx.walletBalanceUsd = saved.getWalletBalanceUsd();
            ctx.minNetEdgeUsd = saved.getMinNetEdgeUsd();
            ctx.minDiffPct = saved.getMinDiffPct();
            ctx.maxOpenPositions = saved.getMaxOpenPositions();
            ctx.maxCapitalPerTradeUsd = saved.getMaxCapitalPerTradeUsd();
            ctx.takeProfitPct = saved.getTakeProfitPct();
            ctx.maxLossUsd = saved.getMaxLossUsd();
            ctx.adaptiveDiffPenaltyPct = saved.getAdaptiveDiffPenaltyPct();
            if (saved.isActive()) {
                recordLog(ctx, "Resumed active " + saved.getMode() + " bot from database | Wallet: $" + saved.getWalletBalanceUsd());
            }
        }
    }

    private void saveUserState(UserBotContext ctx) {
        String key = ctx.username.trim().toLowerCase(Locale.ROOT);
        BotUserStateEntity entity = userStateRepo.findById(key).orElseGet(BotUserStateEntity::new);
        entity.setUsername(key);
        entity.setActive(ctx.active.get());
        entity.setMode(ctx.mode.get());
        entity.setWalletBalanceUsd(ctx.walletBalanceUsd);
        entity.setMinNetEdgeUsd(ctx.minNetEdgeUsd);
        entity.setMinDiffPct(ctx.minDiffPct);
        entity.setMaxOpenPositions(ctx.maxOpenPositions);
        entity.setMaxCapitalPerTradeUsd(ctx.maxCapitalPerTradeUsd);
        entity.setTakeProfitPct(ctx.takeProfitPct);
        entity.setMaxLossUsd(ctx.maxLossUsd);
        entity.setAdaptiveDiffPenaltyPct(ctx.adaptiveDiffPenaltyPct);
        entity.setUpdatedAtIst(nowIst());
        userStateRepo.save(entity);
    }

    private UserBotContext getOrCreateContext(String username) {
        String key = (username == null || username.isBlank()) ? "anonymous" : username.trim().toLowerCase(Locale.ROOT);
        return userContexts.computeIfAbsent(key, k -> {
            UserBotContext ctx = new UserBotContext(username, properties.tradingBot());
            // Load only this user's persisted trades from DB
            tradeRepo.findByOperatorUsernameIgnoreCaseAndStatusOrderByOpenedAtDesc(username, "OPEN")
                    .forEach(r -> ctx.openPositions.put(r.getId(), r.toModel()));
            tradeRepo.findTop50ByOperatorUsernameIgnoreCaseAndStatusOrderByClosedAtDesc(username, "CLOSED")
                    .forEach(r -> ctx.closedPositions.add(r.toModel()));
            return ctx;
        });
    }

    public AutoBotState getState(String username) {
        UserBotContext ctx = getOrCreateContext(username);
        synchronized (ctx) {
            return buildState(ctx);
        }
    }

    private AutoBotState buildState(UserBotContext ctx) {
        var snap = scannerService.getCurrentSnapshot();
        double inrRate = snap != null && snap.inrRates() != null ? snap.inrRates().delta() : 85.0;
        double grossProfitUsd = ctx.closedPositions.stream()
                .filter(p -> p.unrealizedPnlUsd() > 0)
                .mapToDouble(AutoTradePosition::unrealizedPnlUsd).sum();
        double grossProfitInr = ctx.closedPositions.stream()
                .filter(p -> p.unrealizedPnlUsd() > 0)
                .mapToDouble(AutoTradePosition::unrealizedPnlInr).sum();
        double grossLossUsd = ctx.closedPositions.stream()
                .filter(p -> p.unrealizedPnlUsd() < 0)
                .mapToDouble(p -> Math.abs(p.unrealizedPnlUsd())).sum();
        double grossLossInr = ctx.closedPositions.stream()
                .filter(p -> p.unrealizedPnlUsd() < 0)
                .mapToDouble(p -> Math.abs(p.unrealizedPnlInr())).sum();
        double realizedUsd = grossProfitUsd - grossLossUsd;
        double realizedInr = grossProfitInr - grossLossInr;
        int wins = (int) ctx.closedPositions.stream().filter(p -> p.unrealizedPnlUsd() > 0).count();
        int losses = (int) ctx.closedPositions.stream().filter(p -> p.unrealizedPnlUsd() <= 0).count();
        double winRate = (wins + losses) > 0 ? round2((wins * 100.0) / (wins + losses)) : 0.0;
        long now = System.currentTimeMillis();
        int activeCooldowns = (int) ctx.lossCooldownUntilMs.values().stream().filter(t -> t > now).count();

        return new AutoBotState(
                ctx.active.get(),
                ctx.mode.get(),
                round2(ctx.walletBalanceUsd),
                round2(ctx.walletBalanceUsd * inrRate),
                ctx.minNetEdgeUsd,
                ctx.minDiffPct,
                ctx.maxOpenPositions,
                ctx.maxCapitalPerTradeUsd,
                ctx.takeProfitPct,
                ctx.maxLossUsd,
                round2(grossProfitUsd),
                round2(grossProfitInr),
                round2(grossLossUsd),
                round2(grossLossInr),
                round2(realizedUsd),
                round2(realizedInr),
                winRate,
                wins,
                losses,
                activeCooldowns,
                round2(ctx.minDiffPct + ctx.adaptiveDiffPenaltyPct),
                orderClient.getKeyStatusMap(),
                new ArrayList<>(ctx.openPositions.values()),
                new ArrayList<>(ctx.closedPositions),
                new ArrayList<>(ctx.activityLog),
                ctx.lastActionMessage.get()
        );
    }

    public AutoBotState start(String username) {
        UserBotContext ctx = getOrCreateContext(username);
        synchronized (ctx) {
            if ("LIVE".equals(ctx.mode.get()) && !orderClient.hasAnyLivePair()) {
                ctx.active.set(false);
                recordLog(ctx, "Blocked LIVE start: Configure API keys for at least 2 exchanges first.");
                return buildState(ctx);
            }
            ctx.active.set(true);
            saveUserState(ctx);
            recordLog(ctx, "Bot STARTED in " + ctx.mode.get() + " mode | Wallet: $" + round2(ctx.walletBalanceUsd)
                    + " (Runs 24/7 even after logout until you Stop)");
            evaluateUserContext(ctx, scannerService.getCurrentSnapshot());
            return buildState(ctx);
        }
    }

    public AutoBotState stop(String username) {
        UserBotContext ctx = getOrCreateContext(username);
        synchronized (ctx) {
            ctx.active.set(false);
            int openCount = ctx.openPositions.size();
            closeAllInContext(ctx, "KILL_SWITCH_CLOSE_ALL");
            saveUserState(ctx);
            recordLog(ctx, "Bot STOPPED (Kill-Switch) — Closed all " + openCount + " open position(s)");
            return buildState(ctx);
        }
    }

    public AutoBotState setMode(String username, String requestedMode) {
        UserBotContext ctx = getOrCreateContext(username);
        synchronized (ctx) {
            if ("LIVE".equalsIgnoreCase(requestedMode)) {
                if (!orderClient.hasAnyLivePair()) {
                    recordLog(ctx, "Cannot switch to LIVE: Attach API keys for at least 2 exchanges in environment variables.");
                    return buildState(ctx);
                }
                ctx.mode.set("LIVE");
                saveUserState(ctx);
                recordLog(ctx, "Switched to LIVE TRADING mode");
            } else {
                ctx.mode.set("PAPER");
                saveUserState(ctx);
                recordLog(ctx, "Switched to PAPER TRADING mode (100% live-price MTM)");
            }
            return buildState(ctx);
        }
    }

    public AutoBotState updateConfig(
            String username,
            Double walletBalanceUsd, Double minNetEdgeUsd, Double minDiffPct, Integer maxOpenPositions,
            Double maxCapitalPerTradeUsd, Double takeProfitPct, Double maxLossUsd
    ) {
        UserBotContext ctx = getOrCreateContext(username);
        synchronized (ctx) {
            if (walletBalanceUsd != null && walletBalanceUsd >= 1.0) ctx.walletBalanceUsd = round2(walletBalanceUsd);
            if (minNetEdgeUsd != null && minNetEdgeUsd >= 0) ctx.minNetEdgeUsd = minNetEdgeUsd;
            if (minDiffPct != null && minDiffPct >= 0) ctx.minDiffPct = minDiffPct;
            if (maxOpenPositions != null && maxOpenPositions >= 1) ctx.maxOpenPositions = maxOpenPositions;
            if (maxCapitalPerTradeUsd != null && maxCapitalPerTradeUsd >= 1.0) ctx.maxCapitalPerTradeUsd = maxCapitalPerTradeUsd;
            if (takeProfitPct != null && takeProfitPct >= 5) ctx.takeProfitPct = takeProfitPct;
            if (maxLossUsd != null && maxLossUsd >= 0.25) ctx.maxLossUsd = maxLossUsd;
            saveUserState(ctx);
            recordLog(ctx, "Config updated | Wallet: $" + ctx.walletBalanceUsd
                    + " | Max/Trade: $" + ctx.maxCapitalPerTradeUsd
                    + " | Target Profit: " + ctx.takeProfitPct + "%");
            return buildState(ctx);
        }
    }

    public AutoBotState closeAllPositions(String username, String reason) {
        UserBotContext ctx = getOrCreateContext(username);
        synchronized (ctx) {
            closeAllInContext(ctx, reason);
            return buildState(ctx);
        }
    }

    private void closeAllInContext(UserBotContext ctx, String reason) {
        int count = ctx.openPositions.size();
        for (String id : new ArrayList<>(ctx.openPositions.keySet())) {
            AutoTradePosition pos = ctx.openPositions.get(id);
            if (pos != null) {
                closePosition(ctx, pos, reason);
            }
        }
        ctx.openPositions.clear();
        if (count > 0) {
            recordLog(ctx, "Closed ALL " + count + " open trade(s) (" + reason + ") | Wallet: $" + ctx.walletBalanceUsd);
        }
    }

    @Scheduled(fixedDelay = 1000, initialDelay = 2000)
    public void scheduledTick() {
        ScannerSnapshot snap = scannerService.getCurrentSnapshot();
        if (snap == null) return;
        for (UserBotContext ctx : userContexts.values()) {
            if (ctx.active.get() || !ctx.openPositions.isEmpty()) {
                synchronized (ctx) {
                    evaluateUserContext(ctx, snap);
                }
            }
        }
    }

    private void evaluateUserContext(UserBotContext ctx, ScannerSnapshot snapshot) {
        if (snapshot == null || snapshot.quotes() == null) return;
        double inrRate = snapshot.inrRates() != null ? snapshot.inrRates().delta() : 85.0;

        // 1. Update open positions with pure live market Mark-to-Market PnL & check auto-close / expiry settlement
        List<OptionQuote> allLiveQuotes = scannerService.getLatestAllQuotes();
        if (allLiveQuotes == null || allLiveQuotes.isEmpty()) {
            allLiveQuotes = snapshot.quotes();
        }
        LocalDate todayIst = LocalDate.now(scannerService.getAppZoneId());
        LocalTime nowTimeIst = LocalTime.now(scannerService.getAppZoneId());

        for (String id : new ArrayList<>(ctx.openPositions.keySet())) {
            AutoTradePosition pos = ctx.openPositions.get(id);
            if (pos == null) continue;

            OptionQuote live = findMatchingQuote(allLiveQuotes, pos);
            if (live == null) {
                live = findMatchingQuote(snapshot.quotes(), pos);
            }
            double currentSpread = live != null ? live.diffUsd() : pos.currentSpreadUsd();

            double unrealizedUsd = pos.unrealizedPnlUsd();
            if (live != null) {
                double liveBuyExitBid = MarketScannerService.bidForExchange(live, pos.buyExchange());
                double liveSellExitAsk = MarketScannerService.askForExchange(live, pos.sellExchange());
                double longPnlPerUnit = liveBuyExitBid - pos.entryBuyAsk();
                double shortPnlPerUnit = pos.entrySellBid() - liveSellExitAsk;
                double exitFeePerUnit = (liveBuyExitBid + liveSellExitAsk) * (takerFeeBps / 10000.0);
                double entryFeePerUnit = (pos.entryBuyAsk() + pos.entrySellBid()) * (takerFeeBps / 10000.0);
                unrealizedUsd = round2((longPnlPerUnit + shortPnlPerUnit - entryFeePerUnit - exitFeePerUnit) * pos.qty());
            }
            double unrealizedInr = round2(unrealizedUsd * inrRate);

            AutoTradePosition updated = new AutoTradePosition(
                    pos.id(), pos.mode(), pos.asset(), pos.expiry(), pos.strike(), pos.type(),
                    pos.buyExchange(), pos.sellExchange(), pos.qty(),
                    pos.entryBuyAsk(), pos.entrySellBid(), pos.entryCostUsd(),
                    pos.entryNetEdgeUsd(), pos.targetProfitUsd(),
                    round2(currentSpread), unrealizedUsd, unrealizedInr,
                    pos.status(), pos.closeReason(), pos.openedAt(), pos.closedAt()
            );
            ctx.openPositions.put(id, updated);

            double peakPnl = Math.max(ctx.peakPnlMap.getOrDefault(id, unrealizedUsd), unrealizedUsd);
            ctx.peakPnlMap.put(id, peakPnl);
            // Cap per-trade stop-loss proportionally to target profit so 1 loss never wipes out 10 wins
            double effectiveStopLoss = Math.min(ctx.maxLossUsd, Math.max(0.15, round2(pos.targetProfitUsd() * 1.15)));

            String expiryCloseReason = checkExpiryCloseReason(pos.expiry(), todayIst, nowTimeIst, live != null);
            if (expiryCloseReason != null) {
                closePosition(ctx, updated, expiryCloseReason);
            } else if (pos.targetProfitUsd() > 0 && unrealizedUsd >= pos.targetProfitUsd() * 1.35) {
                closePosition(ctx, updated, "TARGET_PROFIT");
            } else if (pos.targetProfitUsd() > 0 && peakPnl >= pos.targetProfitUsd() * 0.60
                    && unrealizedUsd <= peakPnl * 0.65 && unrealizedUsd > 0.02) {
                closePosition(ctx, updated, "TRAILING_PROFIT_LOCK");
            } else if (currentSpread <= 0.05 && unrealizedUsd > 0) {
                closePosition(ctx, updated, "SPREAD_CONVERGED_PROFIT");
            } else if (unrealizedUsd <= -effectiveStopLoss) {
                closePosition(ctx, updated, "STOP_LOSS");
            }
        }

        // 2. If user's bot is active, auto-enter best SAFE_ARB opportunities fitting user's wallet
        if (!ctx.active.get() || ctx.openPositions.size() >= ctx.maxOpenPositions || ctx.walletBalanceUsd < 1.0) {
            return;
        }

        double effectiveMinDiff = ctx.minDiffPct + ctx.adaptiveDiffPenaltyPct;
        long nowMs = System.currentTimeMillis();
        List<OptionQuote> candidates = snapshot.quotes().stream()
                .filter(q -> "SAFE_ARB".equals(q.riskStatus()))
                .filter(q -> checkExpiryCloseReason(q.expiry(), todayIst, nowTimeIst, true) == null)
                .filter(q -> q.netEdge() >= ctx.minNetEdgeUsd)
                .filter(q -> q.diffPct() >= effectiveMinDiff)
                .filter(q -> q.safeFillQty() >= 0.50)
                .filter(this::hasHighProfitProbability)
                .filter(q -> !isInLossCooldown(ctx, q, nowMs))
                .filter(q -> !hasOpenPositionFor(ctx, q))
                .filter(q -> learningAgent.evaluate(ctx.username, q).allowed())
                .sorted(Comparator.comparingDouble((OptionQuote q) -> profitScore(q) * learningAgent.evaluate(ctx.username, q).multiplier()).reversed())
                .toList();

        for (OptionQuote q : candidates) {
            if (ctx.openPositions.size() >= ctx.maxOpenPositions || ctx.walletBalanceUsd < 1.0) break;

            var ai = learningAgent.evaluate(ctx.username, q);
            if (!ai.allowed()) {
                continue;
            }

            double buyAsk = MarketScannerService.askForExchange(q, q.buyOn());
            double buyBid = MarketScannerService.bidForExchange(q, q.buyOn());
            double sellBid = MarketScannerService.bidForExchange(q, q.sellOn());
            double sellAsk = MarketScannerService.askForExchange(q, q.sellOn());
            if (buyAsk <= 0 || sellBid <= 0) continue;

            double tradeBudget = Math.min(Math.min(ctx.maxCapitalPerTradeUsd, 5.0), ctx.walletBalanceUsd);
            if (tradeBudget < 1.0) continue;
            double usableBudget = Math.min(tradeBudget, Math.max(1.0, tradeBudget * 0.75 * ai.multiplier()));
            double maxQtyByCap = round4(usableBudget / buyAsk);
            double safeQty = round4(Math.min(maxQtyByCap, q.safeFillQty()));
            if (safeQty < 0.001) continue;

            double entryCostUsd = round2(safeQty * buyAsk);
            if (entryCostUsd < 0.50 || entryCostUsd > 5.0 || entryCostUsd > ctx.walletBalanceUsd) continue;

            var exec = orderClient.placePairedHedgeOrder(
                    ctx.mode.get(), q.asset(), q.expiry(), q.strike(), q.type(),
                    q.buyOn(), q.sellOn(), safeQty
            );
            if (!exec.success()) {
                recordLog(ctx, "Entry skipped (" + q.asset() + " " + (long) q.strike() + "): " + exec.message());
                continue;
            }

            ctx.walletBalanceUsd = round2(ctx.walletBalanceUsd - entryCostUsd);
            String id = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            double targetProfitUsd = round2(Math.max(0.08, (q.netEdge() * safeQty) * (ctx.takeProfitPct / 100.0)));
            double cappedStopLoss = Math.min(ctx.maxLossUsd, Math.max(0.15, round2(targetProfitUsd * 1.15)));
            double entryLongSpread = buyBid - buyAsk;
            double entryShortSpread = sellBid - sellAsk;
            double entryFee = (buyAsk + sellBid) * (takerFeeBps / 10000.0);
            double initialMtmUsd = round2((entryLongSpread + entryShortSpread - entryFee) * safeQty);

            AutoTradePosition pos = new AutoTradePosition(
                    id, ctx.mode.get(), q.asset(), q.expiry(), q.strike(), q.type(),
                    q.buyOn(), q.sellOn(), safeQty,
                    buyAsk, sellBid, entryCostUsd,
                    q.netEdge(), targetProfitUsd,
                    q.diffUsd(), initialMtmUsd, round2(initialMtmUsd * inrRate),
                    "OPEN", "-", nowIst(), "-"
            );
            ctx.openPositions.put(id, pos);
            ctx.peakPnlMap.put(id, initialMtmUsd);
            tradeRepo.save(TradeExecutionRecord.fromModel(pos, ctx.username));
            saveUserState(ctx);
            recordLog(ctx, "ADDED #" + id + " [" + ctx.mode.get() + "]: " + q.asset() + " " + (long) q.strike()
                    + " " + q.type().getLabel() + " | Qty: " + safeQty
                    + " | Cost: $" + entryCostUsd
                    + " | Target: +$" + targetProfitUsd + " | Stop: -$" + cappedStopLoss
                    + " | " + ai.reason());
        }
    }

    private void closePosition(UserBotContext ctx, AutoTradePosition pos, String reason) {
        var res = orderClient.closePairedHedgeOrder(
                pos.mode(), pos.asset(), pos.expiry(), pos.strike(), pos.type(),
                pos.buyExchange(), pos.sellExchange(), pos.qty()
        );
        ctx.openPositions.remove(pos.id());
        ctx.peakPnlMap.remove(pos.id());
        ctx.walletBalanceUsd = round2(ctx.walletBalanceUsd + pos.entryCostUsd() + pos.unrealizedPnlUsd());

        AutoTradePosition closed = new AutoTradePosition(
                pos.id(), pos.mode(), pos.asset(), pos.expiry(), pos.strike(), pos.type(),
                pos.buyExchange(), pos.sellExchange(), pos.qty(),
                pos.entryBuyAsk(), pos.entrySellBid(), pos.entryCostUsd(),
                pos.entryNetEdgeUsd(), pos.targetProfitUsd(),
                pos.currentSpreadUsd(), pos.unrealizedPnlUsd(), pos.unrealizedPnlInr(),
                "CLOSED", reason, pos.openedAt(), nowIst()
        );
        ctx.closedPositions.add(0, closed);
        tradeRepo.save(TradeExecutionRecord.fromModel(closed, ctx.username));
        learningAgent.retrainForUser(ctx.username);
        saveUserState(ctx);
        if (ctx.closedPositions.size() > 50) {
            ctx.closedPositions.remove(ctx.closedPositions.size() - 1);
        }

        String contractKey = contractKey(pos.asset(), pos.expiry(), pos.strike(), pos.type().name());
        if (pos.unrealizedPnlUsd() < 0 || "STOP_LOSS".equals(reason)) {
            ctx.lossCooldownUntilMs.put(contractKey, System.currentTimeMillis() + 10 * 60 * 1000L);
            ctx.adaptiveDiffPenaltyPct = Math.min(10.0, round2(ctx.adaptiveDiffPenaltyPct + 2.0));
            recordLog(ctx, "LOSS SHIELD ACTIVATED for " + pos.asset() + " " + (long) pos.strike()
                    + " (10m cooldown) | Raised Min Diff % to " + round2(ctx.minDiffPct + ctx.adaptiveDiffPenaltyPct) + "%");
        } else if (pos.unrealizedPnlUsd() > 0 && ctx.adaptiveDiffPenaltyPct > 0) {
            ctx.adaptiveDiffPenaltyPct = Math.max(0.0, round2(ctx.adaptiveDiffPenaltyPct - 0.5));
        }

        recordLog(ctx, "CLOSED #" + pos.id() + " (" + reason + "): PnL $"
                + pos.unrealizedPnlUsd() + " / ₹" + pos.unrealizedPnlInr()
                + " | Wallet Now: $" + ctx.walletBalanceUsd + " [" + res.message() + "]");
    }

    private boolean hasHighProfitProbability(OptionQuote q) {
        double buyAsk = MarketScannerService.askForExchange(q, q.buyOn());
        double buyBid = MarketScannerService.bidForExchange(q, q.buyOn());
        double sellBid = MarketScannerService.bidForExchange(q, q.sellOn());
        double sellAsk = MarketScannerService.askForExchange(q, q.sellOn());
        if (buyAsk <= 0 || sellBid <= 0 || sellAsk <= 0) return false;

        double buySpread = Math.max(0.0, buyAsk - buyBid);
        double sellSpread = Math.max(0.0, sellAsk - sellBid);
        double buySpreadPct = buySpread / buyAsk;
        double sellSpreadPct = sellSpread / sellBid;
        double totalExitSpread = buySpread + sellSpread;

        // Require tight orderbook spreads on BOTH legs and cross-exchange edge > combined exit spread
        return buySpreadPct <= 0.12
                && sellSpreadPct <= 0.12
                && q.diffUsd() > (totalExitSpread * 1.15)
                && q.netEdge() > (totalExitSpread * 0.5);
    }

    private double profitScore(OptionQuote q) {
        double buySpread = MarketScannerService.askForExchange(q, q.buyOn()) - MarketScannerService.bidForExchange(q, q.buyOn());
        double sellSpread = MarketScannerService.askForExchange(q, q.sellOn()) - MarketScannerService.bidForExchange(q, q.sellOn());
        double spreadCost = Math.max(0.25, Math.max(0.0, buySpread) + Math.max(0.0, sellSpread));
        double liquidityFactor = Math.min(10.0, Math.max(1.0, q.safeFillQty()));
        return (q.netEdge() / spreadCost) * liquidityFactor + (q.diffPct() * 0.1);
    }

    private String checkExpiryCloseReason(String expiry, LocalDate todayIst, LocalTime nowTimeIst, boolean hasLiveFeed) {
        if (expiry == null || expiry.isBlank()) return null;
        try {
            LocalDate expDate = LocalDate.parse(expiry);
            if (expDate.isBefore(todayIst)) {
                return "EXPIRY_SETTLED";
            }
            // Delta & Bybit options settle at 08:00 UTC (13:30 IST); auto-close 5 mins prior or if feed stops on expiry day
            if (expDate.isEqual(todayIst) && (!nowTimeIst.isBefore(LocalTime.of(13, 25)) || !hasLiveFeed)) {
                return "EXPIRY_AUTO_CLOSE";
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private boolean isInLossCooldown(UserBotContext ctx, OptionQuote q, long nowMs) {
        Long until = ctx.lossCooldownUntilMs.get(contractKey(q.asset(), q.expiry(), q.strike(), q.type().name()));
        return until != null && until > nowMs;
    }

    private static String contractKey(String asset, String expiry, double strike, String type) {
        return asset + "_" + expiry + "_" + (long) strike + "_" + type;
    }

    private boolean hasOpenPositionFor(UserBotContext ctx, OptionQuote q) {
        return ctx.openPositions.values().stream().anyMatch(p ->
                p.asset().equals(q.asset())
                        && p.expiry().equals(q.expiry())
                        && Double.compare(p.strike(), q.strike()) == 0
                        && p.type() == q.type()
        );
    }

    private OptionQuote findMatchingQuote(List<OptionQuote> quotes, AutoTradePosition pos) {
        return quotes.stream()
                .filter(q -> q.asset().equals(pos.asset())
                        && q.expiry().equals(pos.expiry())
                        && Double.compare(q.strike(), pos.strike()) == 0
                        && q.type() == pos.type())
                .findFirst()
                .orElse(null);
    }

    private void recordLog(UserBotContext ctx, String message) {
        String entry = "[" + nowIst() + "] " + message;
        ctx.lastActionMessage.set(entry);
        ctx.activityLog.add(0, entry);
        if (ctx.activityLog.size() > 15) {
            ctx.activityLog.remove(ctx.activityLog.size() - 1);
        }
    }

    private String nowIst() {
        return ZonedDateTime.now(scannerService.getAppZoneId()).format(TS_FMT);
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static double round4(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }
}
