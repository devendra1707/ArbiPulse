package com.sharkdelta.scanner.controller;

import com.sharkdelta.scanner.model.OptionQuote;
import com.sharkdelta.scanner.model.ScannerSnapshot;
import com.sharkdelta.scanner.service.AutoTradeBotService;
import com.sharkdelta.scanner.service.BotAuthService;
import com.sharkdelta.scanner.service.MarketScannerService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@Controller
public class ScannerController {

    private final MarketScannerService scannerService;
    private final AutoTradeBotService autoTradeBotService;
    private final BotAuthService botAuthService;

    public ScannerController(
            MarketScannerService scannerService,
            AutoTradeBotService autoTradeBotService,
            BotAuthService botAuthService
    ) {
        this.scannerService = scannerService;
        this.autoTradeBotService = autoTradeBotService;
        this.botAuthService = botAuthService;
    }

    @GetMapping("/")
    public String index(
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
            @RequestParam(required = false) Double coinswitchInrRate,
            Model model
    ) {
        ScannerSnapshot snapshot = scannerService.getCurrentSnapshot();
        scannerService.triggerAsyncRefresh();
        var defaults = scannerService.defaultInrRates();
        var rates = new MarketScannerService.InrRates(
                deltaInrRate != null ? deltaInrRate : defaults.delta(),
                bybitInrRate != null ? bybitInrRate : defaults.bybit(),
                sharkInrRate != null ? sharkInrRate : defaults.shark(),
                coinswitchInrRate != null ? coinswitchInrRate : defaults.coinswitch()
        );
        List<OptionQuote> filteredQuotes = scannerService.applyInrRates(
                scannerService.filterQuotes(
                        snapshot.quotes(), asset, expiry, type, sort, minDiffUsd, minDiffPct, minPriceUsd
                ),
                rates,
                capitalUsd
        );
        var hedgePairs = scannerService.buildCallPutHedgePairs(filteredQuotes, capitalUsd, slippagePct, rates);
        var quantityPlans = scannerService.buildQuantityPlans(snapshot.exchangeTickers(), capitalUsd, rates);

        model.addAttribute("snapshot", snapshot);
        model.addAttribute("site", scannerService.getSiteConfig());
        boolean botAuthed = botAuthService.isAuthenticated();
        String botUser = botAuthed ? botAuthService.currentUsername() : "";
        model.addAttribute("botAuthed", botAuthed);
        model.addAttribute("botOperator", botUser);
        model.addAttribute("botState", botAuthed ? autoTradeBotService.getState(botUser) : redactedBotState());
        model.addAttribute("quotes", filteredQuotes);
        model.addAttribute("hedgePairs", hedgePairs);
        model.addAttribute("quantityPlans", quantityPlans);
        model.addAttribute("selectedAsset", asset);
        model.addAttribute("selectedExpiry", expiry);
        model.addAttribute("selectedType", type);
        model.addAttribute("selectedSort", sort);
        model.addAttribute("minDiffUsd", minDiffUsd);
        model.addAttribute("minDiffPct", minDiffPct);
        model.addAttribute("minPriceUsd", minPriceUsd);
        model.addAttribute("capitalUsd", capitalUsd);
        model.addAttribute("slippagePct", slippagePct);
        model.addAttribute("inrRates", rates);
        return "index";
    }

    private com.sharkdelta.scanner.model.AutoBotState redactedBotState() {
        return new com.sharkdelta.scanner.model.AutoBotState(
                false, "LOCKED", 0.0, 0.0, 0.0, 0.0, 0, 0.0, 0.0, 0.0,
                0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0, 0, 0, 0.0,
                java.util.Map.of(), java.util.List.of(), java.util.List.of(),
                java.util.List.of(), "Authentication required"
        );
    }
}
