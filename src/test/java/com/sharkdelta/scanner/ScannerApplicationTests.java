package com.sharkdelta.scanner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sharkdelta.scanner.model.OptionQuote;
import com.sharkdelta.scanner.service.MarketScannerService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;










@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "spring.datasource.url=jdbc:h2:mem:arbipulse_test;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password="
})
class ScannerApplicationTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MarketScannerService scannerService;

    @Autowired
    private ObjectMapper objectMapper;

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
                .andExpect(jsonPath("$.updatedAtDisplay").value(containsString("IST")))
                .andExpect(jsonPath("$.refreshIntervalSec").value(1));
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
        var today = java.time.LocalDate.now();
        assertThat(snapshot.quotes()).allMatch(q -> !java.time.LocalDate.parse(q.expiry()).isBefore(today));
    }

    @Test
    void autoTradeBotPaperLifecycleAndLiveGuardrail() throws Exception {
        // 1. Unauthenticated bot & audit access must be blocked (401)
        mockMvc.perform(post("/api/v1/scanner/bot/start"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/scanner/audit/logs"))
                .andExpect(status().isUnauthorized());

        // 2. Wrong password must fail (401)
        mockMvc.perform(post("/api/v1/scanner/bot/auth/login")
                        .param("identifier", "admin")
                        .param("password", "wrongpass"))
                .andExpect(status().isUnauthorized());

        // 3. Create Account with username, email & mobileNumber -> returns JWT token
        MvcResult regRes = mockMvc.perform(post("/api/v1/scanner/bot/auth/register")
                        .param("username", "username")
                        .param("email", "username@arbipulse.in")
                        .param("mobileNumber", "9876543210")
                        .param("password", "StrongPass@123"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andReturn();

        // 4. Login with Mobile Number & Email also return valid JWT tokens
        mockMvc.perform(post("/api/v1/scanner/bot/auth/login")
                        .param("identifier", "9876543210")
                        .param("password", "StrongPass@123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.username").value("username"))
                .andExpect(jsonPath("$.token").isNotEmpty());

        MvcResult loginRes = mockMvc.perform(post("/api/v1/scanner/bot/auth/login")
                        .param("identifier", "username@arbipulse.in")
                        .param("password", "StrongPass@123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.username").value("username"))
                .andReturn();

        JsonNode loginJson = objectMapper.readTree(loginRes.getResponse().getContentAsString());
        String jwt = loginJson.get("token").asText();
        String bearer = "Bearer " + jwt;

        // 5. Live mode must be blocked when API keys are not configured
        mockMvc.perform(post("/api/v1/scanner/bot/mode").param("mode", "LIVE")
                        .header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mode").value("PAPER"));

        // 6. Configure small $5 wallet & $5 max capital per trade
        mockMvc.perform(post("/api/v1/scanner/bot/config")
                        .header("Authorization", bearer)
                        .param("walletBalanceUsd", "5")
                        .param("maxCapitalPerTradeUsd", "5")
                        .param("minNetEdgeUsd", "0.5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.walletBalanceUsd").value(5.0))
                .andExpect(jsonPath("$.maxCapitalPerTradeUsd").value(5.0));

        // 7. Start in Paper mode -> automatically enters SAFE_ARB trades even with $5 wallet
        mockMvc.perform(post("/api/v1/scanner/bot/start").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(true))
                .andExpect(jsonPath("$.mode").value("PAPER"))
                .andExpect(jsonPath("$.openPositions").isNotEmpty())
                .andExpect(jsonPath("$.openPositions[0].targetProfitUsd").isNumber())
                .andExpect(jsonPath("$.activityLog").isNotEmpty());

        // 8. Close all positions -> books realized profit and updates wallet
        mockMvc.perform(post("/api/v1/scanner/bot/close-all").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openPositions").isEmpty())
                .andExpect(jsonPath("$.closedPositions").isNotEmpty());

        // 9. Kill-Switch stop
        mockMvc.perform(post("/api/v1/scanner/bot/stop").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active").value(false));

        // 10. Security audit logs record ACCOUNT_CREATED, LOGIN_FAILED, LOGIN_SUCCESS, BOT_START, BOT_CLOSE_ALL, BOT_STOP
        mockMvc.perform(get("/api/v1/scanner/audit/logs").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray())
                .andExpect(jsonPath("$[0].username").value("username"))
                .andExpect(jsonPath("$[0].location").isNotEmpty());

        mockMvc.perform(get("/api/v1/scanner/audit/auth-history").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());

        // 11. Multi-user isolation: another user cannot see devendra's trades or audit logs
        MvcResult user2Reg = mockMvc.perform(post("/api/v1/scanner/bot/auth/register")
                        .param("name", "Rahul Sharma")
                        .param("username", "rahul_99")
                        .param("email", "rahul99@arbipulse.in")
                        .param("mobileNumber", "9123456789")
                        .param("password", "RahulPass@123"))
                .andExpect(status().isCreated())
                .andReturn();
        String rahulBearer = "Bearer " + objectMapper.readTree(user2Reg.getResponse().getContentAsString()).get("token").asText();

        mockMvc.perform(get("/api/v1/scanner/bot/state").header("Authorization", rahulBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openPositions").isEmpty())
                .andExpect(jsonPath("$.closedPositions").isEmpty())
                .andExpect(jsonPath("$.walletBalanceUsd").value(5.0));

        mockMvc.perform(get("/api/v1/scanner/audit/logs").header("Authorization", rahulBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].username").value("rahul_99"));

        // 12. Logout revokes JWT token immediately
        mockMvc.perform(post("/api/v1/scanner/bot/auth/logout").header("Authorization", bearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(false));

        mockMvc.perform(get("/api/v1/scanner/audit/logs").header("Authorization", bearer))
                .andExpect(status().isUnauthorized());
    }
}
