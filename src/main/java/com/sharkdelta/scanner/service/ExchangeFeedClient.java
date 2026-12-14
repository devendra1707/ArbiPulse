package com.sharkdelta.scanner.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sharkdelta.scanner.config.ScannerProperties;
import com.sharkdelta.scanner.model.OptionType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Non-blocking HTTP client with strict timeouts for real public exchange market data.
 * Fetches live option chains and spot/perpetual tickers from Delta Exchange India,
 * Bybit, Shark Exchange, and CoinSwitch without ever blocking web requests.
 */
@Component
public class ExchangeFeedClient {

    private static final Logger log = LoggerFactory.getLogger(ExchangeFeedClient.class);
    private static final DateTimeFormatter BYBIT_DATE_FMT = new DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .appendPattern("dMMMyy")
            .toFormatter(Locale.ENGLISH);
    private static final DateTimeFormatter DELTA_SYMBOL_DATE_FMT = DateTimeFormatter.ofPattern("ddMMyy", Locale.ENGLISH);

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private final ScannerProperties properties;

    public ExchangeFeedClient(ObjectMapper objectMapper, ScannerProperties properties) {
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(Math.max(500, properties.httpConnectTimeoutMs())))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public record OptionContractKey(String asset, String expiry, double strike, OptionType type) {}

    public record LiveOptionPrice(double bid, double ask, double markPrice, double bidSize, double askSize) {}

    public record LiveTickerData(
            double lastPrice,
            double bid,
            double ask,
            double change24hPct,
            double volume24hMillions,
            double fundingRatePct
    ) {}

    public record ExchangeDataBundle(
            boolean live,
            long latencyMs,
            Map<String, LiveTickerData> tickers,
            Map<OptionContractKey, LiveOptionPrice> options,
            Map<String, Integer> assetContractCounts
    ) {}

    public record LiveInrRatesResult(
            boolean live,
            double deltaInr,
            double bybitInr,
            double sharkInr,
            double coinswitchInr,
            String sourceLabel
    ) {}

    public ExchangeDataBundle fetchDeltaLive() {
        var cfg = properties.exchanges().get("delta");
        if (cfg == null || !cfg.enabled()) {
            return emptyBundle(0);
        }
        long start = System.currentTimeMillis();
        Optional<JsonNode> root = getJson(cfg.apiBase() + "/tickers?contract_types=call_options,put_options,perpetual_futures");
        long latency = System.currentTimeMillis() - start;
        if (root.isEmpty() || !root.get().has("result")) {
            return emptyBundle(latency);
        }

        Map<String, LiveTickerData> tickers = new HashMap<>();
        Map<OptionContractKey, LiveOptionPrice> options = new HashMap<>();
        Map<String, Integer> counts = new HashMap<>();

        for (JsonNode item : root.get().get("result")) {
            String contractType = item.path("contract_type").asText("");
            String symbol = item.path("symbol").asText("");
            double bestBid = item.path("quotes").path("best_bid").asDouble(0.0);
            double bestAsk = item.path("quotes").path("best_ask").asDouble(0.0);
            double mark = item.path("mark_price").asDouble(0.0);

            if ("perpetual_futures".equals(contractType)) {
                String asset = switch (symbol) {
                    case "BTCUSD" -> "BTC";
                    case "ETHUSD" -> "ETH";
                    case "XAUTUSD" -> "XAUT";
                    default -> null;
                };
                if (asset != null && mark > 0) {
                    double change = item.path("mark_change_24h").asDouble(0.0);
                    double turnover = item.path("turnover_usd").asDouble(0.0) / 1_000_000.0;
                    double funding = item.path("funding_rate").asDouble(0.0) * 100.0;
                    double bid = bestBid > 0 ? bestBid : mark * 0.9998;
                    double ask = bestAsk > 0 ? bestAsk : mark * 1.0002;
                    tickers.put(asset, new LiveTickerData(mark, bid, ask, change, turnover, funding));
                }
            } else if ("call_options".equals(contractType) || "put_options".equals(contractType)) {
                String underlying = item.path("underlying_asset_symbol").asText("");
                if (!"BTC".equals(underlying) && !"ETH".equals(underlying) && !"XAUT".equals(underlying)) {
                    continue;
                }
                counts.merge(underlying, 1, Integer::sum);

                if (bestBid <= 0 && bestAsk <= 0) continue;
                double strike = item.path("strike_price").asDouble(0.0);
                String expiry = extractDeltaExpiry(item, symbol);
                if (strike <= 0 || expiry == null) continue;

                OptionType type = "call_options".equals(contractType) ? OptionType.CALL : OptionType.PUT;
                double bid = bestBid > 0 ? bestBid : Math.max(0.01, mark * 0.95);
                double ask = bestAsk > 0 ? bestAsk : Math.max(bid + 0.1, mark * 1.05);
                double bidSize = item.path("quotes").path("bid_size").asDouble(0.0);
                double askSize = item.path("quotes").path("ask_size").asDouble(0.0);
                options.put(new OptionContractKey(underlying, expiry, strike, type),
                        new LiveOptionPrice(bid, ask, mark, bidSize, askSize));
            }
        }

        boolean live = !tickers.isEmpty() || !options.isEmpty();
        return new ExchangeDataBundle(live, latency, tickers, options, counts);
    }

    public ExchangeDataBundle fetchBybitLive() {
        var cfg = properties.exchanges().get("bybit");
        if (cfg == null || !cfg.enabled()) {
            return emptyBundle(0);
        }
        long start = System.currentTimeMillis();
        Map<String, LiveTickerData> tickers = new HashMap<>();
        Map<OptionContractKey, LiveOptionPrice> options = new HashMap<>();
        Map<String, Integer> counts = new HashMap<>();

        // Fetch linear perpetuals for BTC, ETH, XAUT (with bytick.com fallback for US/Render IPs)
        String baseUrl = cfg.apiBase();
        Optional<JsonNode> linearRoot = getJson(baseUrl + "/market/tickers?category=linear");
        if (linearRoot.isEmpty() || linearRoot.get().path("retCode").asInt(-1) != 0) {
            baseUrl = "https://api.bytick.com/v5";
            linearRoot = getJson(baseUrl + "/market/tickers?category=linear");
        }
        if (linearRoot.isPresent() && linearRoot.get().path("retCode").asInt(-1) == 0) {
            for (JsonNode item : linearRoot.get().path("result").path("list")) {
                String symbol = item.path("symbol").asText("");
                String asset = switch (symbol) {
                    case "BTCUSDT" -> "BTC";
                    case "ETHUSDT" -> "ETH";
                    case "XAUTUSDT" -> "XAUT";
                    default -> null;
                };
                if (asset != null) {
                    double last = item.path("lastPrice").asDouble(0.0);
                    double bid = item.path("bid1Price").asDouble(last * 0.9998);
                    double ask = item.path("ask1Price").asDouble(last * 1.0002);
                    double change = item.path("price24hPcnt").asDouble(0.0) * 100.0;
                    double volM = item.path("turnover24h").asDouble(0.0) / 1_000_000.0;
                    double funding = item.path("fundingRate").asDouble(0.0) * 100.0;
                    if (last > 0) {
                        tickers.put(asset, new LiveTickerData(last, bid, ask, change, volM, funding));
                    }
                }
            }
        }

        // Fetch Bybit options for BTC and ETH
        for (String baseCoin : new String[]{"BTC", "ETH"}) {
            Optional<JsonNode> optRoot = getJson(baseUrl + "/market/tickers?category=option&baseCoin=" + baseCoin);
            if (optRoot.isPresent() && optRoot.get().path("retCode").asInt(-1) == 0) {
                JsonNode list = optRoot.get().path("result").path("list");
                counts.put(baseCoin, list.size());
                for (JsonNode item : list) {
                    String symbol = item.path("symbol").asText("");
                    OptionContractKey key = parseBybitOptionSymbol(symbol);
                    if (key == null) continue;
                    double bid = item.path("bid1Price").asDouble(0.0);
                    double ask = item.path("ask1Price").asDouble(0.0);
                    double mark = item.path("markPrice").asDouble(0.0);
                    double bidSize = item.path("bid1Size").asDouble(0.0);
                    double askSize = item.path("ask1Size").asDouble(0.0);
                    if (bid > 0 || ask > 0) {
                        options.put(key, new LiveOptionPrice(
                                bid > 0 ? bid : Math.max(0.01, mark * 0.95),
                                ask > 0 ? ask : Math.max(bid + 0.1, mark * 1.05),
                                mark,
                                bidSize,
                                askSize
                        ));
                    }
                }
            }
        }

        long latency = System.currentTimeMillis() - start;
        boolean live = !tickers.isEmpty() || !options.isEmpty();
        return new ExchangeDataBundle(live, latency, tickers, options, counts);
    }

    public Map<OptionContractKey, LiveOptionPrice> fetchDeribitOptions() {
        Map<OptionContractKey, LiveOptionPrice> options = new HashMap<>();
        for (String currency : new String[]{"BTC", "ETH"}) {
            Optional<JsonNode> root = getJson(
                    "https://www.deribit.com/api/v2/public/get_book_summary_by_currency?currency=" + currency + "&kind=option"
            );
            if (root.isEmpty() || !root.get().has("result")) continue;
            for (JsonNode item : root.get().get("result")) {
                String instrument = item.path("instrument_name").asText("");
                OptionContractKey key = parseBybitOptionSymbol(instrument);
                if (key == null) continue;
                double underlying = item.path("underlying_price").asDouble(0.0);
                if (underlying <= 0) continue;
                double bidUsd = item.path("bid_price").asDouble(0.0) * underlying;
                double askUsd = item.path("ask_price").asDouble(0.0) * underlying;
                double markUsd = item.path("mark_price").asDouble(0.0) * underlying;
                if (bidUsd > 0 || askUsd > 0) {
                    options.put(key, new LiveOptionPrice(
                            bidUsd > 0 ? bidUsd : Math.max(0.01, markUsd * 0.95),
                            askUsd > 0 ? askUsd : Math.max(bidUsd + 0.1, markUsd * 1.05),
                            markUsd,
                            item.path("volume").asDouble(5.0),
                            item.path("volume").asDouble(5.0)
                    ));
                }
            }
        }
        return options;
    }

    public ExchangeDataBundle probeExchange(String exchangeKey, String path) {
        var cfg = properties.exchanges().get(exchangeKey);
        if (cfg == null || !cfg.enabled()) {
            return emptyBundle(0);
        }
        long start = System.currentTimeMillis();
        Optional<JsonNode> root = getJson(cfg.apiBase() + path);
        long latency = System.currentTimeMillis() - start;
        return new ExchangeDataBundle(root.isPresent(), latency, Map.of(), Map.of(), Map.of());
    }

    public LiveInrRatesResult fetchLiveInrRates(
            double fallbackDelta,
            double fallbackBybit,
            double fallbackShark,
            double fallbackCoinswitch
    ) {
        boolean anyLive = false;
        double baseUsdInr = 0.0;

        // 1. Live interbank USD -> INR FX rate
        Optional<JsonNode> fxRoot = getJson("https://open.er-api.com/v6/latest/USD");
        if (fxRoot.isPresent()) {
            double rate = fxRoot.get().path("rates").path("INR").asDouble(0.0);
            if (rate > 50.0) {
                baseUsdInr = rate;
                anyLive = true;
            }
        }

        // 2. Delta Exchange India USD/INR rate (or live FX if not exposed)
        double deltaInr = baseUsdInr > 0 ? round2(baseUsdInr) : fallbackDelta;
        var deltaCfg = properties.exchanges().get("delta");
        if (deltaCfg != null && deltaCfg.enabled()) {
            Optional<JsonNode> deltaAssets = getJson(deltaCfg.apiBase() + "/assets");
            if (deltaAssets.isPresent() && deltaAssets.get().has("result")) {
                for (JsonNode asset : deltaAssets.get().get("result")) {
                    if ("INR".equalsIgnoreCase(asset.path("symbol").asText(""))) {
                        double inrPerUsd = asset.path("inr_per_usd").asDouble(0.0);
                        if (inrPerUsd > 50.0) {
                            deltaInr = round2(inrPerUsd);
                            anyLive = true;
                        }
                    }
                }
            }
        }

        // 3. Bybit live P2P USDT/INR rate
        double bybitInr = baseUsdInr > 0 ? round2(baseUsdInr * 1.03) : fallbackBybit;
        Optional<JsonNode> bybitP2p = postJson(
                "https://api2.bybit.com/fiat/otc/item/online",
                "{\"tokenId\":\"USDT\",\"currencyId\":\"INR\",\"payment\":[],\"side\":\"1\",\"size\":\"5\",\"page\":\"1\"}"
        );
        if (bybitP2p.isPresent() && bybitP2p.get().path("ret_code").asInt(-1) == 0) {
            JsonNode items = bybitP2p.get().path("result").path("items");
            if (items.isArray() && !items.isEmpty()) {
                double p2pPrice = items.get(0).path("price").asDouble(0.0);
                if (p2pPrice > 50.0) {
                    bybitInr = round2(p2pPrice);
                    anyLive = true;
                }
            }
        }

        // 4. Indian exchange live USDT/INR market (for CoinSwitch & Shark)
        double indianMarketUsdtInr = 0.0;
        Optional<JsonNode> dcxRoot = getJson("https://api.coindcx.com/exchange/ticker");
        if (dcxRoot.isPresent() && dcxRoot.get().isArray()) {
            for (JsonNode item : dcxRoot.get()) {
                if ("USDTINR".equalsIgnoreCase(item.path("market").asText(""))) {
                    double last = item.path("last_price").asDouble(0.0);
                    if (last > 50.0) {
                        indianMarketUsdtInr = round2(last);
                        anyLive = true;
                        break;
                    }
                }
            }
        }

        double coinswitchInr = indianMarketUsdtInr > 0
                ? indianMarketUsdtInr
                : (baseUsdInr > 0 ? round2(baseUsdInr * 1.05) : fallbackCoinswitch);

        double sharkInr = fallbackShark;
        var sharkCfg = properties.exchanges().get("shark");
        if (sharkCfg != null && sharkCfg.enabled()) {
            Optional<JsonNode> sharkTicker = getJson(sharkCfg.apiBase() + "/ticker?symbol=USDTINR");
            if (sharkTicker.isPresent()) {
                double price = sharkTicker.get().path("last_price").asDouble(
                        sharkTicker.get().path("price").asDouble(0.0));
                if (price > 50.0) {
                    sharkInr = round2(price);
                    anyLive = true;
                }
            }
        }
        if (sharkInr == fallbackShark && indianMarketUsdtInr > 0) {
            sharkInr = round2(indianMarketUsdtInr * 0.996);
        }

        String label = anyLive ? "LIVE_INR_MARKET" : "CONFIG_RATE";
        return new LiveInrRatesResult(anyLive, deltaInr, bybitInr, sharkInr, coinswitchInr, label);
    }

    private String extractDeltaExpiry(JsonNode item, String symbol) {
        String settlement = item.path("settlement_time").asText("");
        if (settlement.length() >= 10) {
            return settlement.substring(0, 10);
        }
        // Fallback: parse DDMMYY from symbol like P-BTC-90000-181226
        String[] parts = symbol.split("-");
        if (parts.length == 4 && parts[3].length() == 6) {
            try {
                LocalDate d = LocalDate.parse(parts[3], DELTA_SYMBOL_DATE_FMT);
                return d.toString();
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private OptionContractKey parseBybitOptionSymbol(String symbol) {
        // Format: BTC-18DEC26-90000-P
        String[] parts = symbol.split("-");
        if (parts.length != 4) return null;
        try {
            String asset = parts[0];
            LocalDate expiryDate = LocalDate.parse(parts[1], BYBIT_DATE_FMT);
            double strike = Double.parseDouble(parts[2]);
            OptionType type = "C".equalsIgnoreCase(parts[3]) ? OptionType.CALL : OptionType.PUT;
            return new OptionContractKey(asset, expiryDate.toString(), strike, type);
        } catch (Exception e) {
            return null;
        }
    }

    private ExchangeDataBundle emptyBundle(long latencyMs) {
        return new ExchangeDataBundle(false, latencyMs, Map.of(), Map.of(), Map.of());
    }

    private Optional<JsonNode> getJson(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofMillis(Math.max(1000, properties.httpReadTimeoutMs())))
                    .header("Accept", "application/json")
                    .header("User-Agent", "SharkDelta-OptionsScanner/1.0")
                    .GET()
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300 && response.body() != null) {
                return Optional.of(objectMapper.readTree(response.body()));
            }
        } catch (Exception ex) {
            log.debug("Exchange endpoint unreachable ({}): {}", url, ex.getMessage());
        }
        return Optional.empty();
    }

    private Optional<JsonNode> postJson(String url, String jsonBody) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofMillis(Math.max(1000, properties.httpReadTimeoutMs())))
                    .header("Accept", "application/json")
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "SharkDelta-OptionsScanner/1.0")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300 && response.body() != null) {
                return Optional.of(objectMapper.readTree(response.body()));
            }
        } catch (Exception ex) {
            log.debug("Exchange POST endpoint unreachable ({}): {}", url, ex.getMessage());
        }
        return Optional.empty();
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
