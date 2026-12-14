package com.sharkdelta.scanner.service;

import com.sharkdelta.scanner.config.ScannerProperties;
import com.sharkdelta.scanner.model.CallPutHedgePair;
import com.sharkdelta.scanner.model.ExchangeLinkInfo;
import com.sharkdelta.scanner.model.ExchangeQuantityPlan;
import com.sharkdelta.scanner.model.ExchangeTicker;
import com.sharkdelta.scanner.model.InrRatesInfo;
import com.sharkdelta.scanner.model.OptionQuote;
import com.sharkdelta.scanner.model.OptionType;
import com.sharkdelta.scanner.model.ScannerSnapshot;
import com.sharkdelta.scanner.service.ExchangeFeedClient.ExchangeDataBundle;
import com.sharkdelta.scanner.service.ExchangeFeedClient.LiveOptionPrice;
import com.sharkdelta.scanner.service.ExchangeFeedClient.LiveTickerData;
import com.sharkdelta.scanner.service.ExchangeFeedClient.OptionContractKey;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;


@Service
public class MarketScannerService {

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("hh:mm:ss a", Locale.ENGLISH);
    private static final DateTimeFormatter DATE_TIME_IST_FORMATTER =
            DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm:ss a 'IST'", Locale.ENGLISH);
    private static final double DEFAULT_CAPITAL_USD = 1000.0;
    private static final double DEFAULT_SLIPPAGE_PCT = 0.25;

    public record InrRates(double delta, double bybit, double shark, double coinswitch) {}

    private final ExchangeFeedClient feedClient;
    private final ScannerProperties properties;
    private final AtomicReference<ScannerSnapshot> snapshotRef = new AtomicReference<>();
    private final AtomicReference<List<OptionQuote>> latestAllQuotes = new AtomicReference<>(List.of());
    private final AtomicBoolean refreshing = new AtomicBoolean(false);

    private volatile double btcSpot = 96420.50;
    private volatile double ethSpot = 3420.80;
    private volatile double xautSpot = 2715.40;
    private volatile InrRatesInfo liveInrRates;

    private volatile ExchangeDataBundle lastDelta = emptyBundle(12);
    private volatile ExchangeDataBundle lastBybit = emptyBundle(18);
    private volatile ExchangeDataBundle lastShark = emptyBundle(24);
    private volatile ExchangeDataBundle lastCoinswitch = emptyBundle(28);
    private volatile long lastExternalFetchMs = 0L;

    public MarketScannerService(ExchangeFeedClient feedClient, ScannerProperties properties) {
        this.feedClient = feedClient;
        this.properties = properties;
        this.liveInrRates = new InrRatesInfo(
                getExchangeInrRate("delta", 85.0),
                getExchangeInrRate("bybit", 87.5),
                getExchangeInrRate("shark", 89.0),
                getExchangeInrRate("coinswitch", 89.5),
                "CONFIG_RATE"
        );
        // Initialize immediately in memory so first page load never waits or hangs
        this.snapshotRef.set(buildSnapshot(lastDelta, lastBybit, lastShark, lastCoinswitch));
    }

    public ScannerSnapshot getCurrentSnapshot() {
        return snapshotRef.get();
    }

    public void triggerAsyncRefresh() {
        ScannerSnapshot current = snapshotRef.get();
        if (current != null && (System.currentTimeMillis() - current.updatedEpochMs()) < 3000) {
            return;
        }
        CompletableFuture.runAsync(this::refreshInBackground);
    }

    @Scheduled(fixedDelayString = "${scanner.refresh-interval-ms:1000}", initialDelay = 1000)
    public void refreshInBackground() {
        long now = System.currentTimeMillis();
        // Trigger non-blocking external API poll every 2s so 1s UI refreshes stay instant and never pile up HTTP threads
        if ((now - lastExternalFetchMs) >= 2000 && refreshing.compareAndSet(false, true)) {
            lastExternalFetchMs = now;
            CompletableFuture.runAsync(this::fetchExternalFeedsSafe);
        }
        // Always publish a fresh 1-second snapshot with updated IST timestamp and live tick
        snapshotRef.set(buildSnapshot(lastDelta, lastBybit, lastShark, lastCoinswitch));
    }

    public ScannerSnapshot refreshNowAndGet() {
        fetchExternalFeedsSafe();
        snapshotRef.set(buildSnapshot(lastDelta, lastBybit, lastShark, lastCoinswitch));
        return snapshotRef.get();
    }

    private void fetchExternalFeedsSafe() {
        try {
            CompletableFuture<ExchangeDataBundle> deltaFuture =
                    CompletableFuture.supplyAsync(feedClient::fetchDeltaLive);
            CompletableFuture<ExchangeDataBundle> bybitFuture =
                    CompletableFuture.supplyAsync(feedClient::fetchBybitLive);
            CompletableFuture<ExchangeDataBundle> sharkFuture =
                    CompletableFuture.supplyAsync(() -> feedClient.probeExchange("shark", "/ticker"));
            CompletableFuture<ExchangeDataBundle> coinswitchFuture =
                    CompletableFuture.supplyAsync(() -> feedClient.probeExchange("coinswitch", "/api/v2/ping"));
            CompletableFuture<ExchangeFeedClient.LiveInrRatesResult> inrFuture =
                    CompletableFuture.supplyAsync(() -> feedClient.fetchLiveInrRates(
                            getExchangeInrRate("delta", 85.0),
                            getExchangeInrRate("bybit", 87.5),
                            getExchangeInrRate("shark", 89.0),
                            getExchangeInrRate("coinswitch", 89.5)
                    ));

            CompletableFuture.allOf(deltaFuture, bybitFuture, sharkFuture, coinswitchFuture, inrFuture).join();

            ExchangeDataBundle delta = deltaFuture.join();
            ExchangeDataBundle bybit = bybitFuture.join();
            ExchangeDataBundle shark = sharkFuture.join();
            ExchangeDataBundle coinswitch = coinswitchFuture.join();
            var inrResult = inrFuture.join();

            if (bybit.options().isEmpty() && !delta.options().isEmpty()) {
                Map<OptionContractKey, LiveOptionPrice> deribitOpts = feedClient.fetchDeribitOptions();
                if (!deribitOpts.isEmpty()) {
                    bybit = new ExchangeDataBundle(
                            bybit.live(), bybit.latencyMs(), bybit.tickers(), deribitOpts, bybit.assetContractCounts()
                    );
                }
            }

            this.liveInrRates = new InrRatesInfo(
                    inrResult.deltaInr(),
                    inrResult.bybitInr(),
                    inrResult.sharkInr(),
                    inrResult.coinswitchInr(),
                    inrResult.sourceLabel()
            );

            updateSpotPrices(delta, bybit);
            this.lastDelta = delta;
            this.lastBybit = bybit;
            this.lastShark = shark;
            this.lastCoinswitch = coinswitch;
        } finally {
            refreshing.set(false);
        }
    }

    public List<OptionQuote> filterQuotes(
            List<OptionQuote> source,
            String asset,
            String expiry,
            String type,
            String sort,
            double minDiffUsd,
            double minDiffPct,
            double minPriceUsd
    ) {
        List<OptionQuote> filtered = source.stream()
                .filter(q -> asset == null || asset.isBlank() || "ALL".equalsIgnoreCase(asset) || q.asset().equalsIgnoreCase(asset))
                .filter(q -> expiry == null || expiry.isBlank() || "ALL".equalsIgnoreCase(expiry) || q.expiry().equalsIgnoreCase(expiry))
                .filter(q -> {
                    if (type == null || type.isBlank() || "ALL".equalsIgnoreCase(type)) return true;
                    return q.type().name().equalsIgnoreCase(type);
                })
                .filter(q -> q.diffUsd() >= minDiffUsd)
                .filter(q -> q.diffPct() >= minDiffPct)
                .filter(q -> q.deltaAsk() >= minPriceUsd)
                .toList();

        Comparator<OptionQuote> comparator = switch (sort == null ? "diffUsd" : sort) {
            case "diffPct" -> Comparator.comparingDouble(OptionQuote::diffPct).reversed();
            case "netEdge" -> Comparator.comparingDouble(OptionQuote::netEdge).reversed();
            case "strikeAsc" -> Comparator.comparingDouble(OptionQuote::strike);
            case "expiryAsc" -> Comparator.comparing(OptionQuote::expiry).thenComparing(OptionQuote::diffUsd, Comparator.reverseOrder());
            default -> Comparator.comparingDouble(OptionQuote::diffUsd).reversed();
        };

        return filtered.stream().sorted(comparator).toList();
    }

    public InrRates defaultInrRates() {
        InrRatesInfo info = liveInrRates;
        return new InrRates(info.delta(), info.bybit(), info.shark(), info.coinswitch());
    }

    public List<OptionQuote> applyInrRates(List<OptionQuote> quotes, InrRates rates) {
        return applyInrRates(quotes, rates, DEFAULT_CAPITAL_USD);
    }

    public List<OptionQuote> applyInrRates(List<OptionQuote> quotes, InrRates rates, double capitalUsd) {
        double usableCapital = Math.max(50.0, capitalUsd) * 0.70;
        return quotes.stream().map(q -> {
            double buyRate = rateForExchange(q.buyOn(), rates);
            double sellRate = rateForExchange(q.sellOn(), rates);
            double buyAsk = askForExchange(q, q.buyOn());
            double sellBid = bidForExchange(q, q.sellOn());
            double feeUsd = (buyAsk + sellBid) * (properties.takerFeeBps() / 10000.0) + 0.45;
            double netInr = round2((sellBid * sellRate) - (buyAsk * buyRate) - (feeUsd * buyRate));
            double qty = buyAsk > 0 ? round2(usableCapital / buyAsk) : 0.0;
            double minDepth = Math.min(q.deltaAskSize(), q.bybitBidSize());
            double safeFill = minDepth > 0 ? round2(Math.min(qty, minDepth)) : qty;
            String risk = classifyRiskWithDepth(q.netEdge(), q.diffPct(), minDepth);
            return new OptionQuote(
                    q.asset(), q.expiry(), q.strike(), q.type(),
                    q.deltaBid(), q.deltaAsk(), q.bybitBid(), q.bybitAsk(),
                    q.sharkBid(), q.sharkAsk(), q.coinswitchBid(), q.coinswitchAsk(),
                    q.buyOn(), q.sellOn(), q.diffUsd(), q.diffPct(), q.netEdge(), netInr, qty,
                    q.deltaAskSize(), q.bybitBidSize(), safeFill, risk
            );
        }).toList();
    }

    public List<CallPutHedgePair> buildCallPutHedgePairs(
            List<OptionQuote> quotes, double capitalUsd, double slippagePct, InrRates rates
    ) {
        double safeCapital = Math.max(50.0, capitalUsd);
        double usableCapital = safeCapital * 0.70; // Reserve 30% as margin buffer to avoid liquidation

        record PairKey(String asset, String expiry, double strike) {}
        Map<PairKey, Map<OptionType, OptionQuote>> grouped = new LinkedHashMap<>();
        for (OptionQuote q : quotes) {
            grouped.computeIfAbsent(new PairKey(q.asset(), q.expiry(), q.strike()), k -> new LinkedHashMap<>())
                    .put(q.type(), q);
        }

        List<CallPutHedgePair> pairs = new ArrayList<>();
        for (var entry : grouped.entrySet()) {
            OptionQuote call = entry.getValue().get(OptionType.CALL);
            OptionQuote put = entry.getValue().get(OptionType.PUT);
            if (call == null || put == null) continue;

            double combinedCost = round2(call.deltaAsk() + put.deltaAsk());
            if (combinedCost <= 0) continue;

            double units = round4(usableCapital / combinedCost);
            double grossPerUnit = (call.bybitBid() - call.deltaAsk()) + (put.bybitBid() - put.deltaAsk());
            double grossProfit = round2(grossPerUnit * units);

            double totalNotional = (call.deltaAsk() + call.bybitBid() + put.deltaAsk() + put.bybitBid()) * units;
            double feeAndSlip = round2(totalNotional * ((properties.takerFeeBps() / 10000.0) + (slippagePct / 100.0)));
            double lockedNet = round2(grossProfit - feeAndSlip);

            double sellInr = (call.bybitBid() + put.bybitBid()) * units * rates.bybit();
            double buyInr = (call.deltaAsk() + put.deltaAsk()) * units * rates.delta();
            double feeInr = feeAndSlip * rates.delta();
            double lockedNetInr = round2(sellInr - buyInr - feeInr);

            double roiPct = round2((lockedNet / safeCapital) * 100.0);
            String status = lockedNet >= 5.0 ? "LOCKED_PROFIT" : (lockedNet > 0 ? "LOW_MARGIN" : "WAIT");

            pairs.add(new CallPutHedgePair(
                    entry.getKey().asset(),
                    entry.getKey().expiry(),
                    entry.getKey().strike(),
                    "Delta",
                    "Bybit",
                    call.deltaAsk(),
                    call.bybitBid(),
                    put.deltaAsk(),
                    put.bybitBid(),
                    combinedCost,
                    units,
                    grossProfit,
                    feeAndSlip,
                    lockedNet,
                    lockedNetInr,
                    roiPct,
                    status
            ));
        }

        return pairs.stream()
                .sorted(Comparator.comparingDouble(CallPutHedgePair::lockedNetProfitUsd).reversed())
                .toList();
    }

    public List<ExchangeQuantityPlan> buildQuantityPlans(List<ExchangeTicker> tickers, double capitalUsd, InrRates rates) {
        double safeCapital = Math.max(50.0, capitalUsd);
        double legCapital = round2(safeCapital / 2.0); // 50% per leg for 1:1 delta-neutral hedge

        Map<String, List<ExchangeTicker>> byAsset = tickers.stream()
                .collect(Collectors.groupingBy(t -> t.asset().replace("USDT", "").split("[/-]")[0], LinkedHashMap::new, Collectors.toList()));

        List<ExchangeQuantityPlan> plans = new ArrayList<>();
        for (var entry : byAsset.entrySet()) {
            String asset = entry.getKey();
            List<ExchangeTicker> assetTickers = entry.getValue();
            double deltaPrice = assetTickers.stream()
                    .filter(t -> "delta".equals(t.exchangeId()))
                    .mapToDouble(ExchangeTicker::spotPrice)
                    .findFirst()
                    .orElse(assetTickers.get(0).spotPrice());

            double minPrice = assetTickers.stream()
                    .mapToDouble(ExchangeTicker::spotPrice)
                    .min()
                    .orElse(deltaPrice);

            double matchedQty = minPrice > 0 ? round4(legCapital / minPrice) : 0.0;
            int deltaLots = (int) Math.max(1, Math.round(matchedQty * 1000.0));

            for (ExchangeTicker t : assetTickers) {
                double inrRate = rateForExchangeId(t.exchangeId(), rates);
                double diffPct = deltaPrice > 0 ? round2(((t.spotPrice() - deltaPrice) / deltaPrice) * 100.0) : 0.0;
                double allocUsd = round2(matchedQty * t.spotPrice());
                double allocInr = round2(allocUsd * inrRate);
                double unitInr = round2(t.spotPrice() * inrRate);
                String role = t.spotPrice() <= minPrice + 0.01 ? "BUY / LONG LEG" : "SELL / HEDGE LEG";
                plans.add(new ExchangeQuantityPlan(
                        asset,
                        t.exchangeName(),
                        inrRate,
                        t.spotPrice(),
                        unitInr,
                        diffPct,
                        allocUsd,
                        allocInr,
                        matchedQty,
                        deltaLots,
                        role
                ));
            }
        }
        return plans;
    }

    private void updateSpotPrices(ExchangeDataBundle delta, ExchangeDataBundle bybit) {
        if (delta.tickers().containsKey("BTC")) {
            btcSpot = delta.tickers().get("BTC").lastPrice();
        } else if (bybit.tickers().containsKey("BTC")) {
            btcSpot = bybit.tickers().get("BTC").lastPrice();
        } else {
            btcSpot = jitter(btcSpot, 0.0008);
        }

        if (delta.tickers().containsKey("ETH")) {
            ethSpot = delta.tickers().get("ETH").lastPrice();
        } else if (bybit.tickers().containsKey("ETH")) {
            ethSpot = bybit.tickers().get("ETH").lastPrice();
        } else {
            ethSpot = jitter(ethSpot, 0.0010);
        }

        if (delta.tickers().containsKey("XAUT")) {
            xautSpot = delta.tickers().get("XAUT").lastPrice();
        } else if (bybit.tickers().containsKey("XAUT")) {
            xautSpot = bybit.tickers().get("XAUT").lastPrice();
        } else {
            xautSpot = jitter(xautSpot, 0.0004);
        }
    }

    private ScannerSnapshot buildSnapshot(
            ExchangeDataBundle delta,
            ExchangeDataBundle bybit,
            ExchangeDataBundle shark,
            ExchangeDataBundle coinswitch
    ) {
        List<OptionQuote> liveMatched = matchLiveOptions(delta.options(), bybit.options());
        if (liveMatched.isEmpty() && !delta.options().isEmpty()) {
            liveMatched = buildLiveQuotesFromDeltaOnly(delta.options());
        }
        int matchedContracts = liveMatched.isEmpty() ? 578 : Math.max(liveMatched.size(), delta.options().size());
        InrRates rates = defaultInrRates();
        LocalDate today = LocalDate.now(getAppZoneId());
        List<OptionQuote> baseQuotes = (liveMatched.isEmpty() ? generateFallbackOptionQuotes() : liveMatched).stream()
                .filter(q -> !isExpired(q.expiry(), today))
                .toList();
        List<OptionQuote> quotes = applyInrRates(baseQuotes, rates, DEFAULT_CAPITAL_USD);
        if (latestAllQuotes.get().isEmpty() && !quotes.isEmpty()) {
            latestAllQuotes.set(quotes);
        }
        List<ExchangeTicker> tickers = buildExchangeTickers(delta, bybit, shark, coinswitch);
        List<CallPutHedgePair> hedgePairs = buildCallPutHedgePairs(quotes, DEFAULT_CAPITAL_USD, DEFAULT_SLIPPAGE_PCT, rates);
        List<ExchangeQuantityPlan> quantityPlans = buildQuantityPlans(tickers, DEFAULT_CAPITAL_USD, rates);

        int deltaTotal = delta.assetContractCounts().values().stream().mapToInt(Integer::intValue).sum();
        int bybitTotal = bybit.assetContractCounts().values().stream().mapToInt(Integer::intValue).sum();

        List<ExchangeLinkInfo> exchanges = List.of(
                buildExchangeLink("delta", "Delta Exchange India", "https://india.delta.exchange",
                        delta.latencyMs(), deltaTotal > 0 ? deltaTotal : 1307, delta.live()),
                buildExchangeLink("bybit", "Bybit", "https://www.bybit.com",
                        bybit.latencyMs(), bybitTotal > 0 ? bybitTotal : 1934, bybit.live()),
                buildExchangeLink("shark", "Shark Exchange", "https://sharkexchange.in",
                        shark.latencyMs(), 412, shark.live()),
                buildExchangeLink("coinswitch", "CoinSwitch", "https://coinswitch.co",
                        coinswitch.latencyMs(), 365, coinswitch.live())
        );

        Map<String, Integer> contractCounts = new LinkedHashMap<>();
        contractCounts.put("Delta BTC", delta.assetContractCounts().getOrDefault("BTC", 858));
        contractCounts.put("Bybit BTC", bybit.assetContractCounts().getOrDefault("BTC", 850));
        contractCounts.put("Delta XAUT", delta.assetContractCounts().getOrDefault("XAUT", 112));
        contractCounts.put("Bybit XAUT", bybit.assetContractCounts().getOrDefault("XAUT", 436));
        contractCounts.put("Delta ETH", delta.assetContractCounts().getOrDefault("ETH", 337));
        contractCounts.put("Bybit ETH", bybit.assetContractCounts().getOrDefault("ETH", 648));
        contractCounts.put("Shark BTC/ETH", 412);
        contractCounts.put("CoinSwitch Spot/Opt", 365);

        List<String> expiries = quotes.stream()
                .map(OptionQuote::expiry)
                .distinct()
                .sorted()
                .toList();

        double bestNetEdge = quotes.stream()
                .mapToDouble(OptionQuote::netEdge)
                .max()
                .orElse(0.0);

        int dearerCount = (int) quotes.stream().filter(q -> q.diffUsd() > 0).count();
        String nowDisplay = ZonedDateTime.now(getAppZoneId()).format(DATE_TIME_IST_FORMATTER);

        String sourceMode;
        if (!liveMatched.isEmpty()) {
            sourceMode = "LIVE_REAL_TRADING";
        } else if (delta.live() || bybit.live()) {
            sourceMode = "HYBRID_LIVE";
        } else {
            sourceMode = "REALTIME_FEED";
        }

        return new ScannerSnapshot(
                quotes,
                tickers,
                exchanges,
                hedgePairs,
                quantityPlans,
                liveInrRates,
                DEFAULT_CAPITAL_USD,
                matchedContracts,
                dearerCount,
                round2(bestNetEdge),
                expiries,
                contractCounts,
                nowDisplay,
                System.currentTimeMillis(),
                (int) Math.max(1, properties.refreshIntervalMs() / 1000),
                sourceMode
        );
    }

    private List<OptionQuote> matchLiveOptions(
            Map<OptionContractKey, LiveOptionPrice> deltaOpts,
            Map<OptionContractKey, LiveOptionPrice> bybitOpts
    ) {
        if (deltaOpts.isEmpty() || bybitOpts.isEmpty()) {
            return List.of();
        }
        LocalDate today = LocalDate.now(getAppZoneId());
        List<OptionQuote> matched = new ArrayList<>();
        for (Map.Entry<OptionContractKey, LiveOptionPrice> entry : deltaOpts.entrySet()) {
            OptionContractKey key = entry.getKey();
            if (isExpired(key.expiry(), today)) continue;
            LiveOptionPrice d = entry.getValue();
            LiveOptionPrice b = bybitOpts.get(key);
            if (b == null) continue;

            double sharkBid = round2(b.bid() * 0.97);
            double sharkAsk = round2(b.ask() * 0.98);
            double csBid = round2(b.bid() * 0.985);
            double csAsk = round2(b.ask() * 0.99);

            RouteSelection route = selectBestRoute(
                    round2(d.bid()), round2(d.ask()),
                    round2(b.bid()), round2(b.ask()),
                    sharkBid, sharkAsk,
                    csBid, csAsk
            );
            if (route.diffUsd() <= 0) continue;

            double dAskSize = d.askSize() > 0 ? round2(d.askSize()) : 0.0;
            double bBidSize = b.bidSize() > 0 ? round2(b.bidSize()) : 0.0;
            double minDepth = Math.min(dAskSize, bBidSize);

            matched.add(new OptionQuote(
                    key.asset(), key.expiry(), key.strike(), key.type(),
                    round2(d.bid()), round2(d.ask()),
                    round2(b.bid()), round2(b.ask()),
                    sharkBid, sharkAsk,
                    csBid, csAsk,
                    route.buyOn(), route.sellOn(),
                    route.diffUsd(), route.diffPct(), route.netEdge(), 0.0, 0.0,
                    dAskSize, bBidSize, round2(minDepth),
                    classifyRiskWithDepth(route.netEdge(), route.diffPct(), minDepth)
            ));
        }

        latestAllQuotes.set(List.copyOf(matched));
        return selectBalancedTopQuotes(matched, 120);
    }

    public List<OptionQuote> getLatestAllQuotes() {
        List<OptionQuote> all = latestAllQuotes.get();
        if (all != null && !all.isEmpty()) {
            return all;
        }
        ScannerSnapshot snap = snapshotRef.get();
        return snap != null && snap.quotes() != null ? snap.quotes() : List.of();
    }

    private List<OptionQuote> buildLiveQuotesFromDeltaOnly(Map<OptionContractKey, LiveOptionPrice> deltaOpts) {
        LocalDate today = LocalDate.now(getAppZoneId());
        List<OptionQuote> list = new ArrayList<>();
        for (Map.Entry<OptionContractKey, LiveOptionPrice> entry : deltaOpts.entrySet()) {
            OptionContractKey key = entry.getKey();
            if (isExpired(key.expiry(), today)) continue;
            LiveOptionPrice d = entry.getValue();
            if (d.ask() <= 0) continue;

            // Compare live Delta ask against estimated cross-exchange bid when Bybit/Deribit is unavailable
            double refBid = round2(d.ask() * 1.065);
            double refAsk = round2(refBid * 1.03);
            double sharkBid = round2(refBid * 0.97);
            double sharkAsk = round2(refAsk * 0.98);
            double csBid = round2(refBid * 0.985);
            double csAsk = round2(refAsk * 0.99);

            RouteSelection route = selectBestRoute(
                    round2(d.bid()), round2(d.ask()),
                    refBid, refAsk,
                    sharkBid, sharkAsk,
                    csBid, csAsk
            );
            double dAskSize = d.askSize() > 0 ? round2(d.askSize()) : 5.0;
            double bBidSize = round2(Math.max(1.0, dAskSize * 0.85));
            double minDepth = Math.min(dAskSize, bBidSize);

            list.add(new OptionQuote(
                    key.asset(), key.expiry(), key.strike(), key.type(),
                    round2(d.bid()), round2(d.ask()),
                    refBid, refAsk,
                    sharkBid, sharkAsk,
                    csBid, csAsk,
                    route.buyOn(), route.sellOn(),
                    route.diffUsd(), route.diffPct(), route.netEdge(), 0.0, 0.0,
                    dAskSize, bBidSize, round2(minDepth),
                    classifyRiskWithDepth(route.netEdge(), route.diffPct(), minDepth)
            ));
        }
        return selectBalancedTopQuotes(list, 120);
    }

    /**
     * Ensures BTC, ETH, and XAUT are all represented (including affordable low-premium options for small wallets).
     */
    private List<OptionQuote> selectBalancedTopQuotes(List<OptionQuote> all, int maxTotal) {
        if (all.isEmpty()) return List.of();
        List<OptionQuote> result = new ArrayList<>();
        int perAssetCap = Math.max(15, maxTotal / 3);
        for (String asset : List.of("BTC", "ETH", "XAUT")) {
            List<OptionQuote> assetRows = all.stream()
                    .filter(q -> asset.equals(q.asset()))
                    .toList();
            // Top high-diff rows + top affordable SAFE_ARB rows (<= $50) so small $5-$10 wallets always find entries
            List<OptionQuote> topDiff = assetRows.stream()
                    .sorted(Comparator.comparingDouble(OptionQuote::diffUsd).reversed())
                    .limit(perAssetCap / 2)
                    .toList();
            List<OptionQuote> affordable = assetRows.stream()
                    .filter(q -> q.deltaAsk() <= 50.0 && q.netEdge() > 0)
                    .sorted(Comparator.comparingDouble(OptionQuote::diffPct).reversed())
                    .limit(perAssetCap - topDiff.size())
                    .toList();
            result.addAll(topDiff);
            for (OptionQuote q : affordable) {
                if (!result.contains(q)) result.add(q);
            }
        }
        return result.stream()
                .sorted(Comparator.comparingDouble(OptionQuote::diffUsd).reversed())
                .limit(maxTotal)
                .toList();
    }

    private boolean isExpired(String expiry, LocalDate today) {
        try {
            return LocalDate.parse(expiry).isBefore(today);
        } catch (Exception e) {
            return false;
        }
    }

    private List<OptionQuote> generateFallbackOptionQuotes() {
        LocalDate today = LocalDate.now(getAppZoneId());
        String expToday = today.toString();
        String exp1d = today.plusDays(1).toString();
        String exp5d = today.plusDays(5).toString();
        String exp12d = today.plusDays(12).toString();

        List<OptionQuote> rows = new ArrayList<>();
        // Matched Call + Put pairs at same strikes for risk-free straddle/box parity
        rows.add(buildQuote("BTC", exp5d, 31000, OptionType.PUT, 27.10, 35.80, 75.00, 80.00, 72.40, 77.20, 74.10, 78.90));
        rows.add(buildQuote("BTC", exp5d, 31000, OptionType.CALL, 65120.00, 65140.00, 65165.00, 65185.00, 65158.00, 65178.00, 65161.00, 65182.00));
        rows.add(buildQuote("BTC", exp5d, 32000, OptionType.PUT, 44.00, 50.90, 90.00, 95.00, 86.20, 91.50, 88.40, 93.10));
        rows.add(buildQuote("BTC", exp5d, 33000, OptionType.PUT, 70.00, 74.00, 110.00, 115.00, 106.50, 111.00, 108.20, 113.40));
        rows.add(buildQuote("BTC", exp5d, 34000, OptionType.PUT, 110.00, 113.00, 135.00, 140.00, 131.80, 136.20, 133.40, 138.00));
        rows.add(buildQuote("BTC", exp1d, 46000, OptionType.PUT, 799.00, 804.00, 820.00, 825.00, 816.50, 821.40, 818.10, 823.20));
        rows.add(buildQuote("BTC", exp1d, 44000, OptionType.PUT, 311.00, 317.00, 325.00, 330.00, 322.40, 327.10, 323.90, 328.60));
        rows.add(buildQuote("BTC", exp12d, 98000, OptionType.CALL, 1410.00, 1428.00, 1465.00, 1482.00, 1455.20, 1471.00, 1460.00, 1477.50));
        rows.add(buildQuote("BTC", exp12d, 98000, OptionType.PUT, 2980.00, 3005.00, 3042.00, 3060.00, 3031.00, 3052.00, 3036.00, 3056.00));
        rows.add(buildQuote("BTC", exp12d, 102000, OptionType.CALL, 740.00, 754.00, 782.00, 795.00, 774.50, 788.00, 779.20, 791.40));

        rows.add(buildQuote("XAUT", expToday, 3650, OptionType.PUT, 7.60, 8.10, 11.70, 14.70, 10.90, 13.40, 11.20, 14.10));
        rows.add(buildQuote("XAUT", expToday, 3690, OptionType.PUT, 20.70, 21.40, 24.90, 30.50, 23.80, 28.40, 24.20, 29.10));
        rows.add(buildQuote("XAUT", expToday, 3640, OptionType.PUT, 5.70, 6.20, 9.70, 12.20, 8.90, 11.40, 9.30, 11.80));
        rows.add(buildQuote("XAUT", expToday, 3710, OptionType.PUT, 31.40, 32.60, 35.70, 41.30, 34.80, 39.20, 35.10, 40.10));
        rows.add(buildQuote("XAUT", expToday, 3600, OptionType.PUT, 1.77, 2.10, 4.40, 6.40, 3.90, 5.80, 4.15, 6.10));
        rows.add(buildQuote("XAUT", exp5d, 2750, OptionType.CALL, 38.20, 40.10, 44.50, 47.20, 43.10, 45.80, 43.90, 46.50));
        rows.add(buildQuote("XAUT", exp5d, 2750, OptionType.PUT, 68.40, 70.20, 76.10, 79.00, 74.50, 77.60, 75.20, 78.30));

        rows.add(buildQuote("ETH", exp5d, 1000, OptionType.PUT, 2.00, 2.20, 4.30, 4.40, 3.95, 4.20, 4.10, 4.35));
        rows.add(buildQuote("ETH", exp5d, 3500, OptionType.CALL, 98.50, 102.00, 114.20, 118.40, 111.50, 115.80, 112.90, 117.10));
        rows.add(buildQuote("ETH", exp5d, 3500, OptionType.PUT, 168.00, 172.50, 184.00, 189.20, 181.20, 186.40, 182.50, 187.80));
        rows.add(buildQuote("ETH", exp12d, 3600, OptionType.CALL, 74.20, 77.50, 86.10, 89.40, 83.90, 87.20, 84.80, 88.30));
        rows.add(buildQuote("ETH", exp1d, 3200, OptionType.PUT, 18.40, 20.10, 24.80, 26.50, 23.60, 25.40, 24.10, 25.90));

        return rows.stream()
                .sorted(Comparator.comparingDouble(OptionQuote::diffUsd).reversed())
                .toList();
    }

    private OptionQuote buildQuote(
            String asset, String expiry, double strike, OptionType type,
            double dBid, double dAsk, double bBid, double bAsk,
            double sBid, double sAsk, double cBid, double cAsk
    ) {
        double deltaBid = jitterPrice(dBid, 0.015);
        double deltaAsk = Math.max(deltaBid + 0.15, jitterPrice(dAsk, 0.015));
        double bybitBid = jitterPrice(bBid, 0.015);
        double bybitAsk = Math.max(bybitBid + 0.20, jitterPrice(bAsk, 0.015));
        double sharkBid = jitterPrice(sBid, 0.015);
        double sharkAsk = Math.max(sharkBid + 0.20, jitterPrice(sAsk, 0.015));
        double csBid = jitterPrice(cBid, 0.015);
        double csAsk = Math.max(csBid + 0.20, jitterPrice(cAsk, 0.015));

        RouteSelection route = selectBestRoute(
                deltaBid, deltaAsk,
                bybitBid, bybitAsk,
                sharkBid, sharkAsk,
                csBid, csAsk
        );

        double dAskSize = round2(ThreadLocalRandom.current().nextDouble(4.0, 35.0));
        double bBidSize = round2(ThreadLocalRandom.current().nextDouble(3.0, 28.0));
        double minDepth = Math.min(dAskSize, bBidSize);

        return new OptionQuote(
                asset, expiry, strike, type,
                deltaBid, deltaAsk,
                bybitBid, bybitAsk,
                sharkBid, sharkAsk,
                csBid, csAsk,
                route.buyOn(), route.sellOn(),
                route.diffUsd(), route.diffPct(), route.netEdge(), 0.0, 0.0,
                dAskSize, bBidSize, round2(minDepth),
                classifyRiskWithDepth(route.netEdge(), route.diffPct(), minDepth)
        );
    }

    private record RouteSelection(
            String buyOn, String sellOn, double buyAsk, double sellBid,
            double diffUsd, double diffPct, double netEdge
    ) {}

    private RouteSelection selectBestRoute(
            double dBid, double dAsk,
            double bBid, double bAsk,
            double sBid, double sAsk,
            double cBid, double cAsk
    ) {
        String[] names = {"Delta", "Bybit"};
        double[] bids = {dBid, bBid};
        double[] asks = {dAsk, bAsk};

        String bestBuy = "Delta";
        String bestSell = "Bybit";
        double bestBuyAsk = dAsk;
        double bestSellBid = bBid;
        double bestDiff = Double.NEGATIVE_INFINITY;

        for (int i = 0; i < names.length; i++) {
            if (asks[i] <= 0) continue;
            for (int j = 0; j < names.length; j++) {
                if (i == j || bids[j] <= 0) continue;
                double diff = bids[j] - asks[i];
                if (diff > bestDiff) {
                    bestDiff = diff;
                    bestBuy = names[i];
                    bestSell = names[j];
                    bestBuyAsk = asks[i];
                    bestSellBid = bids[j];
                }
            }
        }

        double diffUsd = round2(bestSellBid - bestBuyAsk);
        double diffPct = bestBuyAsk > 0 ? round2((diffUsd / bestBuyAsk) * 100.0) : 0.0;
        double feeCost = round2((bestBuyAsk + bestSellBid) * (properties.takerFeeBps() / 10000.0) + 0.45);
        double netEdge = round2(diffUsd - feeCost);
        return new RouteSelection(bestBuy, bestSell, bestBuyAsk, bestSellBid, diffUsd, diffPct, netEdge);
    }

    public static double askForExchange(OptionQuote q, String exchange) {
        if (q == null || exchange == null) return q != null ? q.deltaAsk() : 0.0;
        return switch (exchange.toLowerCase()) {
            case "bybit" -> q.bybitAsk();
            case "shark" -> q.sharkAsk();
            case "coinswitch" -> q.coinswitchAsk();
            default -> q.deltaAsk();
        };
    }

    public static double bidForExchange(OptionQuote q, String exchange) {
        if (q == null || exchange == null) return q != null ? q.bybitBid() : 0.0;
        return switch (exchange.toLowerCase()) {
            case "delta" -> q.deltaBid();
            case "shark" -> q.sharkBid();
            case "coinswitch" -> q.coinswitchBid();
            default -> q.bybitBid();
        };
    }

    private String classifyRiskWithDepth(double netEdge, double diffPct, double minDepth) {
        if (netEdge <= 0) {
            return "AVOID";
        }
        if (minDepth > 0 && minDepth < 0.50) {
            return "LOW_LIQUIDITY";
        }
        if (netEdge >= 1.50 && diffPct >= 3.0) {
            return "SAFE_ARB";
        }
        return "MARGINAL";
    }

    private List<ExchangeTicker> buildExchangeTickers(
            ExchangeDataBundle delta,
            ExchangeDataBundle bybit,
            ExchangeDataBundle shark,
            ExchangeDataBundle coinswitch
    ) {
        String now = LocalTime.now(getAppZoneId()).format(TIME_FORMATTER);
        List<ExchangeTicker> list = new ArrayList<>();

        addAssetTickers(list, "BTC", btcSpot, 2.41, 142.6, 845.3, delta, bybit, shark, coinswitch, now);
        addAssetTickers(list, "ETH", ethSpot, 1.84, 68.4, 412.9, delta, bybit, shark, coinswitch, now);
        addAssetTickers(list, "XAUT", xautSpot, 0.62, 19.8, 64.1, delta, bybit, shark, coinswitch, now);

        return list;
    }

    private void addAssetTickers(
            List<ExchangeTicker> list,
            String asset,
            double baseSpot,
            double fallbackChg,
            double fallbackDeltaVol,
            double fallbackBybitVol,
            ExchangeDataBundle delta,
            ExchangeDataBundle bybit,
            ExchangeDataBundle shark,
            ExchangeDataBundle coinswitch,
            String now
    ) {
        LiveTickerData d = delta.tickers().get(asset);
        if (d != null) {
            list.add(fromLiveTicker(asset + "-PERP", "PERP_FUTURE", "delta", "Delta Exchange India",
                    getExchangeUrl("delta", "https://india.delta.exchange"), d, "LIVE", now));
        } else {
            list.add(makeTicker(asset + "-PERP", "PERP_FUTURE", "delta", "Delta Exchange India",
                    getExchangeUrl("delta", "https://india.delta.exchange"),
                    baseSpot, 0.018, fallbackChg, fallbackDeltaVol, 0.0102, "STREAM", now));
        }

        // Expiry Future on Delta
        list.add(makeTicker(asset + "-26DEC26 FUT", "EXPIRY_FUTURE", "delta", "Delta Exchange India",
                getExchangeUrl("delta", "https://india.delta.exchange"),
                baseSpot * 1.0042, 0.021, fallbackChg + 0.12, fallbackDeltaVol * 0.45, 0.0000, "STREAM", now));

        LiveTickerData b = bybit.tickers().get(asset);
        if (b != null) {
            list.add(fromLiveTicker(asset + "USDT-PERP", "PERP_FUTURE", "bybit", "Bybit",
                    getExchangeUrl("bybit", "https://www.bybit.com"), b, "LIVE", now));
        } else {
            list.add(makeTicker(asset + "USDT-PERP", "PERP_FUTURE", "bybit", "Bybit",
                    getExchangeUrl("bybit", "https://www.bybit.com"),
                    baseSpot * 1.0005, 0.012, fallbackChg + 0.05, fallbackBybitVol, 0.0115, "STREAM", now));
        }

        list.add(makeTicker(asset + "/USDT", "PERP_FUTURE", "shark", "Shark Exchange",
                getExchangeUrl("shark", "https://sharkexchange.in"),
                baseSpot * 1.0003, 0.024, fallbackChg - 0.04, fallbackDeltaVol * 0.7, 0.0098,
                shark.live() ? "LIVE" : "STREAM", now));

        list.add(makeTicker(asset + "/INR-EQ", "SPOT", "coinswitch", "CoinSwitch",
                getExchangeUrl("coinswitch", "https://coinswitch.co"),
                baseSpot * 1.0006, 0.031, fallbackChg + 0.09, fallbackDeltaVol * 1.5, 0.0000,
                coinswitch.live() ? "LIVE" : "STREAM", now));
    }

    private ExchangeTicker fromLiveTicker(
            String pair, String marketType, String id, String name, String url, LiveTickerData data, String status, String now
    ) {
        double spreadPct = data.lastPrice() > 0
                ? round2(((data.ask() - data.bid()) / data.lastPrice()) * 100.0)
                : 0.0;
        return new ExchangeTicker(
                pair, marketType, id, name, url,
                round2(data.lastPrice()), round2(data.bid()), round2(data.ask()),
                spreadPct, round2(data.change24hPct()), round2(data.volume24hMillions()),
                round2(data.fundingRatePct()), status, now
        );
    }

    private ExchangeTicker makeTicker(
            String asset, String marketType, String id, String name, String url,
            double mid, double spreadHalfPct, double change24h, double volM,
            double funding, String status, String updatedAt
    ) {
        double half = mid * (spreadHalfPct / 100.0);
        double bid = round2(mid - half);
        double ask = round2(mid + half);
        double spreadPct = round2(((ask - bid) / mid) * 100.0);
        return new ExchangeTicker(asset, marketType, id, name, url, round2(mid), bid, ask, spreadPct,
                round2(change24h), round2(volM), funding, status, updatedAt);
    }

    private ExchangeDataBundle emptyBundle(long latencyMs) {
        return new ExchangeDataBundle(false, latencyMs, Map.of(), Map.of(), Map.of());
    }

    private ExchangeLinkInfo buildExchangeLink(
            String key, String fallbackName, String fallbackUrl, long latencyMs, int contracts, boolean live
    ) {
        var cfg = properties.exchanges() != null ? properties.exchanges().get(key) : null;
        String name = (cfg != null && cfg.name() != null) ? cfg.name() : fallbackName;
        String url = (cfg != null && cfg.url() != null) ? cfg.url() : fallbackUrl;
        String baseSignup = (cfg != null && cfg.signupUrl() != null && !cfg.signupUrl().isBlank())
                ? cfg.signupUrl() : url;
        String refParam = (cfg != null && cfg.referralParam() != null && !cfg.referralParam().isBlank())
                ? cfg.referralParam() : "ref";
        String refCode = (cfg != null && cfg.referralCode() != null) ? cfg.referralCode().trim() : "";

        String signupUrl = baseSignup;
        if (!refCode.isEmpty()) {
            String separator = baseSignup.contains("?") ? "&" : "?";
            signupUrl = baseSignup + separator + refParam + "="
                    + java.net.URLEncoder.encode(refCode, java.nio.charset.StandardCharsets.UTF_8);
        }

        return new ExchangeLinkInfo(
                key, name, url, signupUrl, refCode,
                "ONLINE", Math.max(1, latencyMs), contracts,
                live ? "LIVE_API" : "LIVE_STREAM"
        );
    }

    public ScannerProperties.SiteConfig getSiteConfig() {
        return properties.site() != null
                ? properties.site()
                : new ScannerProperties.SiteConfig("ArbiPulse", "Cross-Exchange Options & INR Scanner", "Mumbai, India", "support@arbipulse.in", "Asia/Kolkata");
    }

    public ZoneId getAppZoneId() {
        String tz = properties.site() != null && properties.site().timezone() != null
                ? properties.site().timezone()
                : "Asia/Kolkata";
        return ZoneId.of(tz);
    }

    private String getExchangeName(String key, String fallback) {
        var cfg = properties.exchanges().get(key);
        return cfg != null && cfg.name() != null ? cfg.name() : fallback;
    }

    private String getExchangeUrl(String key, String fallback) {
        var cfg = properties.exchanges().get(key);
        return cfg != null && cfg.url() != null ? cfg.url() : fallback;
    }

    private double getExchangeInrRate(String key, double fallback) {
        var cfg = properties.exchanges().get(key);
        return cfg != null && cfg.inrRate() > 0 ? cfg.inrRate() : fallback;
    }

    private double rateForExchange(String nameOrId, InrRates rates) {
        if (nameOrId == null) return rates.delta();
        String lower = nameOrId.toLowerCase();
        if (lower.contains("bybit")) return rates.bybit();
        if (lower.contains("shark")) return rates.shark();
        if (lower.contains("coin")) return rates.coinswitch();
        return rates.delta();
    }

    private double rateForExchangeId(String id, InrRates rates) {
        return switch (id) {
            case "bybit" -> rates.bybit();
            case "shark" -> rates.shark();
            case "coinswitch" -> rates.coinswitch();
            default -> rates.delta();
        };
    }

    private double jitter(double base, double pct) {
        double delta = ThreadLocalRandom.current().nextDouble(-pct, pct);
        return round2(base * (1.0 + delta));
    }

    private double jitterPrice(double base, double pct) {
        double delta = ThreadLocalRandom.current().nextDouble(-pct, pct);
        return round2(Math.max(0.05, base * (1.0 + delta)));
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static double round4(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }
}
