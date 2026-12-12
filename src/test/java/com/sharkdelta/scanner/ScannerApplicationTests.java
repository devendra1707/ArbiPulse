package com.sharkdelta.scanner;

import com.sharkdelta.scanner.model.OptionQuote;
import com.sharkdelta.scanner.service.MarketScannerService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;









@SpringBootTest
@AutoConfigureMockMvc
class ScannerApplicationTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MarketScannerService scannerService;

    @Test
    void indexPageLoadsImmediatelyWithAllExchanges() throws Exception {
        long start = System.currentTimeMillis();
        mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("ArbiPulse")))
                .andExpect(content().string(containsString("Options Cross Scanner")))
                .andExpect(content().string(containsString("Delta Exchange India")))
                .andExpect(content().string(containsString("Shark Exchange")))
                .andExpect(content().string(containsString("CoinSwitch")))
                .andExpect(content().string(containsString("Bybit")))
                .andExpect(content().string(containsString("ARBIPULSE_DELTA")))
                .andExpect(content().string(containsString("Mumbai, Maharashtra, India")));
        long elapsedMs = System.currentTimeMillis() - start;
        assertThat(elapsedMs).isLessThan(2000);
        mockMvc.perform(get("/api/v1/scanner/exchanges"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].signupUrl").value(containsString("code=ARBIPULSE_DELTA")));
    }

    @Test
    void apiSnapshotReturnsQuotesAndTickers() throws Exception {
        mockMvc.perform(get("/api/v1/scanner/snapshot")
                        .param("asset", "BTC")
                        .param("capitalUsd", "2000")
                        .param("deltaInrRate", "85")
                        .param("sharkInrRate", "89"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quotes").isArray())
                .andExpect(jsonPath("$.exchanges.length()").value(4))
                .andExpect(jsonPath("$.exchangeTickers").isArray())
                .andExpect(jsonPath("$.hedgePairs").isArray())
                .andExpect(jsonPath("$.quantityPlans[0].inrRate").value(85.0))
                .andExpect(jsonPath("$.capitalUsd").value(2000.0))
                .andExpect(jsonPath("$.refreshIntervalSec").value(60));
        mockMvc.perform(get("/api/v1/scanner/exchanges"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].signupUrl").value(containsString("code=ARBIPULSE_DELTA")));
    }

    @Test
    void manualRefreshEndpointRefreshesImmediately() throws Exception {
        mockMvc.perform(post("/api/v1/scanner/refresh"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REFRESHED"));
        mockMvc.perform(get("/api/v1/scanner/exchanges"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].signupUrl").value(containsString("code=ARBIPULSE_DELTA")));
    }

    @Test
    void keepAlivePingAndStatsWork() throws Exception {
        mockMvc.perform(get("/api/v1/scanner/ping"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ALIVE"));

        mockMvc.perform(get("/api/v1/scanner/keep-alive"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.intervalMs").value(5000));
        mockMvc.perform(get("/api/v1/scanner/exchanges"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].signupUrl").value(containsString("code=ARBIPULSE_DELTA")));
    }

    @Test
    void filterQuotesRespectsAssetAndType() {
        var snapshot = scannerService.getCurrentSnapshot();
        List<OptionQuote> btcPuts = scannerService.filterQuotes(
                snapshot.quotes(), "BTC", "ALL", "PUT", "diffUsd", 0, 0, 0
        );
        assertThat(btcPuts).isNotEmpty();
        assertThat(btcPuts).allMatch(q -> "BTC".equals(q.asset()) && "PUT".equals(q.type().name()));
    }
}
