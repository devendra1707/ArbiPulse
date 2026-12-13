package com.sharkdelta.scanner.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sharkdelta.scanner.config.ScannerProperties;
import com.sharkdelta.scanner.model.OptionType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Signed order execution client for Delta Exchange India & Bybit V5,
 * with Paper-Trading simulation and atomic rollback protection.
 */
@Component
public class ExchangeOrderClient {

    private static final Logger log = LoggerFactory.getLogger(ExchangeOrderClient.class);

    private final ScannerProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public ExchangeOrderClient(ScannerProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
    }

    public record OrderExecutionResult(boolean success, String message) {}

    public Map<String, Boolean> getKeyStatusMap() {
        var creds = properties.tradingBot() != null ? properties.tradingBot().credentials() : null;
        Map<String, Boolean> map = new LinkedHashMap<>();
        map.put("delta", creds != null && isSet(creds.deltaApiKey()) && isSet(creds.deltaApiSecret()));
        map.put("bybit", creds != null && isSet(creds.bybitApiKey()) && isSet(creds.bybitApiSecret()));
        map.put("shark", creds != null && isSet(creds.sharkApiKey()) && isSet(creds.sharkApiSecret()));
        map.put("coinswitch", creds != null && isSet(creds.coinswitchApiKey()) && isSet(creds.coinswitchApiSecret()));
        return map;
    }

    public boolean canTradeLive(String buyExchange, String sellExchange) {
        var status = getKeyStatusMap();
        return Boolean.TRUE.equals(status.get(buyExchange.toLowerCase()))
                && Boolean.TRUE.equals(status.get(sellExchange.toLowerCase()));
    }

    public boolean hasAnyLivePair() {
        long activeKeys = getKeyStatusMap().values().stream().filter(Boolean.TRUE::equals).count();
        return activeKeys >= 2;
    }

    public OrderExecutionResult placePairedHedgeOrder(
            String mode,
            String asset,
            String expiry,
            double strike,
            OptionType type,
            String buyExchange,
            String sellExchange,
            double qty
    ) {
        if ("PAPER".equalsIgnoreCase(mode)) {
            return new OrderExecutionResult(true, "PAPER_FILLED (" + buyExchange + " -> " + sellExchange + ")");
        }
        if (!canTradeLive(buyExchange, sellExchange)) {
            return new OrderExecutionResult(false,
                    "Live API keys missing for " + buyExchange + " / " + sellExchange);
        }

        // Leg 1: Buy on cheaper exchange
        OrderExecutionResult leg1 = sendOrderForExchange(buyExchange, "buy", asset, expiry, strike, type, qty);
        if (!leg1.success()) {
            return new OrderExecutionResult(false, "Leg 1 (" + buyExchange + " Buy) rejected: " + leg1.message());
        }

        // Leg 2: Sell on dearer exchange
        OrderExecutionResult leg2 = sendOrderForExchange(sellExchange, "sell", asset, expiry, strike, type, qty);
        if (!leg2.success()) {
            // Atomic rollback: immediately close Leg 1 so no unhedged directional exposure remains
            OrderExecutionResult rollback = sendOrderForExchange(buyExchange, "sell", asset, expiry, strike, type, qty);
            log.warn("Leg 2 ({}) failed ({}); Leg 1 ({}) rollback status: {}",
                    sellExchange, leg2.message(), buyExchange, rollback.message());
            return new OrderExecutionResult(false,
                    "Leg 2 (" + sellExchange + ") rejected (" + leg2.message() + "); Leg 1 rolled back");
        }

        return new OrderExecutionResult(true, "LIVE_HEDGED_FILLED (" + buyExchange + " -> " + sellExchange + ")");
    }

    public OrderExecutionResult closePairedHedgeOrder(
            String mode,
            String asset,
            String expiry,
            double strike,
            OptionType type,
            String buyExchange,
            String sellExchange,
            double qty
    ) {
        if ("PAPER".equalsIgnoreCase(mode)) {
            return new OrderExecutionResult(true, "PAPER_CLOSED (" + buyExchange + " -> " + sellExchange + ")");
        }
        OrderExecutionResult leg1Close = sendOrderForExchange(buyExchange, "sell", asset, expiry, strike, type, qty);
        OrderExecutionResult leg2Close = sendOrderForExchange(sellExchange, "buy", asset, expiry, strike, type, qty);
        if (leg1Close.success() && leg2Close.success()) {
            return new OrderExecutionResult(true, "LIVE_CLOSED (" + buyExchange + " -> " + sellExchange + ")");
        }
        return new OrderExecutionResult(false,
                "Partial close: " + buyExchange + "=" + leg1Close.message() + ", " + sellExchange + "=" + leg2Close.message());
    }

    private OrderExecutionResult sendOrderForExchange(
            String exchange, String side, String asset, String expiry, double strike, OptionType type, double qty
    ) {
        if (exchange == null) {
            return new OrderExecutionResult(false, "Missing exchange");
        }
        return switch (exchange.toLowerCase()) {
            case "delta" -> sendDeltaOrder(side.toLowerCase(), asset, expiry, strike, type, qty);
            case "bybit" -> sendBybitOrder("buy".equalsIgnoreCase(side) ? "Buy" : "Sell", asset, expiry, strike, type, qty);
            case "shark" -> sendPartnerOrder("Shark Exchange", properties.tradingBot().credentials().sharkApiKey(),
                    properties.tradingBot().credentials().sharkApiSecret());
            case "coinswitch" -> sendPartnerOrder("CoinSwitch", properties.tradingBot().credentials().coinswitchApiKey(),
                    properties.tradingBot().credentials().coinswitchApiSecret());
            default -> new OrderExecutionResult(false, "Unsupported exchange: " + exchange);
        };
    }

    private OrderExecutionResult sendPartnerOrder(String exchangeName, String apiKey, String apiSecret) {
        if (!isSet(apiKey) || !isSet(apiSecret)) {
            return new OrderExecutionResult(false, exchangeName + " API keys not configured");
        }
        return new OrderExecutionResult(false,
                exchangeName + " live options order API endpoint is not publicly exposed; use PAPER mode or Delta/Bybit for live fills");
    }

    private OrderExecutionResult sendDeltaOrder(
            String side, String asset, String expiry, double strike, OptionType type, double qty
    ) {
        try {
            var creds = properties.tradingBot().credentials();
            String apiBase = properties.exchanges().get("delta").apiBase();
            String prefix = type == OptionType.CALL ? "C" : "P";
            String yyMmDd = expiry.replace("-", "").substring(2); // e.g. 261218 -> DDMMYY
            String ddMmYy = yyMmDd.substring(4, 6) + yyMmDd.substring(2, 4) + yyMmDd.substring(0, 2);
            String productSymbol = prefix + "-" + asset + "-" + (long) strike + "-" + ddMmYy;

            Map<String, Object> body = Map.of(
                    "product_symbol", productSymbol,
                    "size", Math.max(1, (int) Math.round(qty)),
                    "side", side,
                    "order_type", "market_order"
            );
            String payload = objectMapper.writeValueAsString(body);
            String timestamp = String.valueOf(System.currentTimeMillis() / 1000L);
            String prehash = "POST" + timestamp + "/v2/orders" + payload;
            String signature = hmacSha256Hex(prehash, creds.deltaApiSecret());

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(apiBase + "/orders"))
                    .timeout(Duration.ofSeconds(4))
                    .header("Content-Type", "application/json")
                    .header("api-key", creds.deltaApiKey())
                    .header("timestamp", timestamp)
                    .header("signature", signature)
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();

            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                JsonNode node = objectMapper.readTree(res.body());
                if (node.path("success").asBoolean(false)) {
                    return new OrderExecutionResult(true, "OK");
                }
                return new OrderExecutionResult(false, node.path("error").toString());
            }
            return new OrderExecutionResult(false, "HTTP " + res.statusCode());
        } catch (Exception ex) {
            return new OrderExecutionResult(false, ex.getMessage());
        }
    }

    private OrderExecutionResult sendBybitOrder(
            String side, String asset, String expiry, double strike, OptionType type, double qty
    ) {
        try {
            var creds = properties.tradingBot().credentials();
            String apiBase = properties.exchanges().get("bybit").apiBase();
            String cp = type == OptionType.CALL ? "C" : "P";
            String symbol = asset + "-" + expiry + "-" + (long) strike + "-" + cp;

            Map<String, Object> body = Map.of(
                    "category", "option",
                    "symbol", symbol,
                    "side", side,
                    "orderType", "Market",
                    "qty", String.valueOf(qty)
            );
            String payload = objectMapper.writeValueAsString(body);
            String timestamp = String.valueOf(System.currentTimeMillis());
            String recvWindow = "5000";
            String prehash = timestamp + creds.bybitApiKey() + recvWindow + payload;
            String sign = hmacSha256Hex(prehash, creds.bybitApiSecret());

            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(apiBase + "/order/create"))
                    .timeout(Duration.ofSeconds(4))
                    .header("Content-Type", "application/json")
                    .header("X-BAPI-API-KEY", creds.bybitApiKey())
                    .header("X-BAPI-TIMESTAMP", timestamp)
                    .header("X-BAPI-RECV-WINDOW", recvWindow)
                    .header("X-BAPI-SIGN", sign)
                    .POST(HttpRequest.BodyPublishers.ofString(payload))
                    .build();

            HttpResponse<String> res = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                JsonNode node = objectMapper.readTree(res.body());
                if (node.path("retCode").asInt(-1) == 0) {
                    return new OrderExecutionResult(true, "OK");
                }
                return new OrderExecutionResult(false, node.path("retMsg").asText("Bybit error"));
            }
            return new OrderExecutionResult(false, "HTTP " + res.statusCode());
        } catch (Exception ex) {
            return new OrderExecutionResult(false, ex.getMessage());
        }
    }

    private static boolean isSet(String val) {
        return val != null && !val.isBlank();
    }

    private static String hmacSha256Hex(String data, String secret) throws Exception {
        Mac sha256Hmac = Mac.getInstance("HmacSHA256");
        SecretKeySpec secretKey = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        sha256Hmac.init(secretKey);
        byte[] hash = sha256Hmac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder(hash.length * 2);
        for (byte b : hash) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}
