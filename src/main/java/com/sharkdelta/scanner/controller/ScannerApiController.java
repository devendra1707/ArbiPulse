package com.sharkdelta.scanner.controller;

import com.sharkdelta.scanner.entity.SecurityAuditLog;
import com.sharkdelta.scanner.model.AutoBotState;
import com.sharkdelta.scanner.model.ExchangeLinkInfo;
import com.sharkdelta.scanner.model.OptionQuote;
import com.sharkdelta.scanner.model.ScannerSnapshot;
import com.sharkdelta.scanner.service.AutoTradeBotService;
import com.sharkdelta.scanner.service.BotAuthService;
import com.sharkdelta.scanner.service.KeepAliveScheduler;
import com.sharkdelta.scanner.service.MarketScannerService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;




















@RestController
@RequestMapping("/api/v1/scanner")
public class ScannerApiController {

    private final MarketScannerService scannerService;
    private final KeepAliveScheduler keepAliveScheduler;
    private final AutoTradeBotService autoTradeBotService;
    private final BotAuthService botAuthService;

    public ScannerApiController(
            MarketScannerService scannerService,
            KeepAliveScheduler keepAliveScheduler,
            AutoTradeBotService autoTradeBotService,
            BotAuthService botAuthService
    ) {
        this.scannerService = scannerService;
        this.keepAliveScheduler = keepAliveScheduler;
        this.autoTradeBotService = autoTradeBotService;
        this.botAuthService = botAuthService;
    }

    @GetMapping("/snapshot")
    public ResponseEntity<ScannerSnapshot> getSnapshot(
            @RequestParam(defaultValue = "ALL") String asset,
            @RequestParam(defaultValue = "ALL") String expiry,
            @RequestParam(defaultValue = "ALL") String type,
            @RequestParam(defaultValue = "diffUsd") String sort,
            @RequestParam(defaultValue = "0") double minDiffUsd,
            @RequestParam(defaultValue = "0") double minDiffPct,
            @RequestParam(defaultValue = "0") double minPriceUsd,
            @RequestParam(defaultValue = "1000") double capitalUsd,
            @RequestParam(defaultValue = "0.25") double slippagePct,
            @RequestParam(required = false) Double deltaInrRate,
            @RequestParam(required = false) Double bybitInrRate,
            @RequestParam(required = false) Double sharkInrRate,
            @RequestParam(required = false) Double coinswitchInrRate
    ) {
        ScannerSnapshot snapshot = scannerService.getCurrentSnapshot();
        var defaults = scannerService.defaultInrRates();
        var rates = new MarketScannerService.InrRates(
                deltaInrRate != null ? deltaInrRate : defaults.delta(),
                bybitInrRate != null ? bybitInrRate : defaults.bybit(),
                sharkInrRate != null ? sharkInrRate : defaults.shark(),
                coinswitchInrRate != null ? coinswitchInrRate : defaults.coinswitch()
        );
        List<OptionQuote> filtered = scannerService.applyInrRates(
                scannerService.filterQuotes(
                        snapshot.quotes(), asset, expiry, type, sort, minDiffUsd, minDiffPct, minPriceUsd
                ),
                rates,
                capitalUsd
        );
        var hedgePairs = scannerService.buildCallPutHedgePairs(filtered, capitalUsd, slippagePct, rates);
        var quantityPlans = scannerService.buildQuantityPlans(snapshot.exchangeTickers(), capitalUsd, rates);

        double bestFilteredNet = filtered.stream()
                .mapToDouble(OptionQuote::netEdge)
                .max()
                .orElse(0.0);

        ScannerSnapshot response = new ScannerSnapshot(
                filtered,
                snapshot.exchangeTickers(),
                snapshot.exchanges(),
                hedgePairs,
                quantityPlans,
                snapshot.inrRates(),
                capitalUsd,
                snapshot.matchedContracts(),
                snapshot.dearerCount(),
                Math.round(bestFilteredNet * 100.0) / 100.0,
                snapshot.expiries(),
                snapshot.contractCounts(),
                snapshot.updatedAtDisplay(),
                snapshot.updatedEpochMs(),
                snapshot.refreshIntervalSec(),
                snapshot.sourceMode()
        );
        return ResponseEntity.ok(response);
    }

    @GetMapping("/exchanges")
    public ResponseEntity<List<ExchangeLinkInfo>> getExchanges() {
        return ResponseEntity.ok(scannerService.getCurrentSnapshot().exchanges());
    }

    @PostMapping("/refresh")
    public ResponseEntity<java.util.Map<String, Object>> triggerRefresh() {
        var snap = scannerService.refreshNowAndGet();
        return ResponseEntity.ok(java.util.Map.of(
                "status", "REFRESHED",
                "updatedAt", snap.updatedAtDisplay(),
                "sourceMode", snap.sourceMode()
        ));
    }

    @GetMapping("/ping")
    public ResponseEntity<java.util.Map<String, Object>> ping() {
        var snap = scannerService.getCurrentSnapshot();
        return ResponseEntity.ok(java.util.Map.of(
                "status", "ALIVE",
                "uptimeSeconds", keepAliveScheduler.getUptimeSeconds(),
                "sourceMode", snap.sourceMode(),
                "timestamp", System.currentTimeMillis()
        ));
    }

    @GetMapping("/keep-alive")
    public ResponseEntity<java.util.Map<String, Object>> keepAliveStats() {
        return ResponseEntity.ok(keepAliveScheduler.getStats());
    }

    @GetMapping("/health")
    public ResponseEntity<java.util.Map<String, Object>> health() {
        var snap = scannerService.getCurrentSnapshot();
        return ResponseEntity.ok(java.util.Map.of(
                "status", "UP",
                "sourceMode", snap.sourceMode(),
                "updatedAt", snap.updatedAtDisplay()
        ));
    }

    @PostMapping("/bot/auth/register")
    public ResponseEntity<java.util.Map<String, Object>> botRegister(
            @RequestParam(required = false) String name,
            @RequestParam String username,
            @RequestParam String email,
            @RequestParam String mobileNumber,
            @RequestParam String password,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        var result = botAuthService.register(name, username, email, mobileNumber, password, request, response);
        if (!result.success()) {
            return ResponseEntity.badRequest().body(java.util.Map.of(
                    "authenticated", false,
                    "message", result.message()
            ));
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(java.util.Map.of(
                "authenticated", true,
                "tokenType", "Bearer",
                "token", result.token(),
                "username", result.username(),
                "email", result.email(),
                "mobileNumber", result.mobileNumber(),
                "message", result.message()
        ));
    }

    @PostMapping("/bot/auth/login")
    public ResponseEntity<java.util.Map<String, Object>> botLogin(
            @RequestParam(required = false) String identifier,
            @RequestParam(required = false) String username,
            @RequestParam String password,
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        String id = (identifier != null && !identifier.isBlank()) ? identifier : username;
        var result = botAuthService.login(id, password, request, response);
        if (!result.success()) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(java.util.Map.of(
                    "authenticated", false,
                    "message", result.message()
            ));
        }
        return ResponseEntity.ok(java.util.Map.of(
                "authenticated", true,
                "tokenType", "Bearer",
                "token", result.token(),
                "username", result.username(),
                "email", result.email(),
                "mobileNumber", result.mobileNumber(),
                "message", result.message()
        ));
    }

    @PostMapping("/bot/auth/logout")
    public ResponseEntity<java.util.Map<String, Object>> botLogout(
            HttpServletRequest request,
            HttpServletResponse response
    ) {
        botAuthService.logout(request, response);
        return ResponseEntity.ok(java.util.Map.of("authenticated", false, "message", "Logged out"));
    }

    @GetMapping("/bot/auth/status")
    public ResponseEntity<java.util.Map<String, Object>> botAuthStatus() {
        return ResponseEntity.ok(botAuthService.getAuthStatus());
    }

    @GetMapping("/audit/logs")
    public ResponseEntity<List<SecurityAuditLog>> auditLogs(
            @RequestParam(required = false) String eventType,
            @RequestParam(required = false) String ipAddress
    ) {
        return ResponseEntity.ok(botAuthService.filterAuditLogsForUser(
                botAuthService.currentUsername(), eventType, ipAddress
        ));
    }

    @GetMapping("/audit/auth-history")
    public ResponseEntity<List<SecurityAuditLog>> authHistory() {
        return ResponseEntity.ok(
                botAuthService.getRecentAuditLogsForUser(botAuthService.currentUsername()).stream()
                        .filter(l -> l.getEventType().startsWith("LOGIN")
                                || "LOGOUT".equals(l.getEventType())
                                || "ACCOUNT_CREATED".equals(l.getEventType()))
                        .toList()
        );
    }

    @GetMapping("/bot/state")
    public ResponseEntity<AutoBotState> botState() {
        return ResponseEntity.ok(autoTradeBotService.getState(botAuthService.currentUsername()));
    }

    @PostMapping("/bot/start")
    public ResponseEntity<AutoBotState> botStart(HttpServletRequest request) {
        String user = botAuthService.currentUsername();
        var state = autoTradeBotService.start(user);
        botAuthService.logAction("BOT_START", request, "Mode=" + state.mode() + ", Wallet=$" + state.walletBalanceUsd());
        return ResponseEntity.ok(state);
    }

    @PostMapping("/bot/stop")
    public ResponseEntity<AutoBotState> botStop(HttpServletRequest request) {
        String user = botAuthService.currentUsername();
        var state = autoTradeBotService.stop(user);
        botAuthService.logAction("BOT_STOP", request, "Kill-Switch triggered");
        return ResponseEntity.ok(state);
    }

    @PostMapping("/bot/close-all")
    public ResponseEntity<AutoBotState> botCloseAll(HttpServletRequest request) {
        String user = botAuthService.currentUsername();
        var state = autoTradeBotService.closeAllPositions(user, "MANUAL_CLOSE_ALL");
        botAuthService.logAction("BOT_CLOSE_ALL", request, "Closed all open positions");
        return ResponseEntity.ok(state);
    }

    @PostMapping("/bot/mode")
    public ResponseEntity<AutoBotState> botMode(@RequestParam String mode, HttpServletRequest request) {
        String user = botAuthService.currentUsername();
        var state = autoTradeBotService.setMode(user, mode);
        botAuthService.logAction("BOT_MODE_CHANGE", request, "Requested=" + mode + ", ActiveMode=" + state.mode());
        return ResponseEntity.ok(state);
    }

    @PostMapping("/bot/config")
    public ResponseEntity<AutoBotState> botConfig(
            @RequestParam(required = false) Double walletBalanceUsd,
            @RequestParam(required = false) Double minNetEdgeUsd,
            @RequestParam(required = false) Double minDiffPct,
            @RequestParam(required = false) Integer maxOpenPositions,
            @RequestParam(required = false) Double maxCapitalPerTradeUsd,
            @RequestParam(required = false) Double takeProfitPct,
            @RequestParam(required = false) Double maxLossUsd,
            HttpServletRequest request
    ) {
        String user = botAuthService.currentUsername();
        var state = autoTradeBotService.updateConfig(
                user, walletBalanceUsd, minNetEdgeUsd, minDiffPct, maxOpenPositions,
                maxCapitalPerTradeUsd, takeProfitPct, maxLossUsd
        );
        botAuthService.logAction("BOT_CONFIG_UPDATE", request,
                "Wallet=$" + state.walletBalanceUsd() + ", MaxCap=$" + state.maxCapitalPerTradeUsd()
                        + ", TP=" + state.takeProfitPct() + "%, MaxLoss=$" + state.maxLossUsd());
        return ResponseEntity.ok(state);
    }
}
