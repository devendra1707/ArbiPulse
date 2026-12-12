package com.sharkdelta.scanner.controller;

import com.sharkdelta.scanner.model.ExchangeLinkInfo;
import com.sharkdelta.scanner.model.OptionQuote;
import com.sharkdelta.scanner.model.ScannerSnapshot;
import com.sharkdelta.scanner.service.KeepAliveScheduler;
import com.sharkdelta.scanner.service.MarketScannerService;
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

    public ScannerApiController(MarketScannerService scannerService, KeepAliveScheduler keepAliveScheduler) {
        this.scannerService = scannerService;
        this.keepAliveScheduler = keepAliveScheduler;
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
}
