(() => {
    let isPaused = false;
    let refreshIntervalSec = 1;
    let countdown = 1;
    let activeTab = "all";
    let customInrOverride = false;
    let botJwtToken = null;
    let snapshotInFlight = false;
    let botInFlight = false;
    let botPollTick = 0;

    const authHeaders = () => (botJwtToken ? { Authorization: `Bearer ${botJwtToken}` } : {});

    const el = (id) => document.getElementById(id);

    const fmtNum = (n, decimals = 2) => {
        if (n === null || n === undefined || Number.isNaN(Number(n))) return "0.00";
        return Number(n).toLocaleString("en-US", {
            minimumFractionDigits: decimals,
            maximumFractionDigits: decimals
        });
    };

    const fmtInt = (n) => Number(n).toLocaleString("en-US");

    function getFilters() {
        const filters = {
            asset: el("assetFilter").value,
            expiry: el("expiryFilter").value,
            type: el("typeFilter").value,
            sort: el("sortFilter").value,
            minDiffUsd: el("minDiffUsd").value || "0",
            minDiffPct: el("minDiffPct").value || "0",
            minPriceUsd: el("minPriceUsd").value || "0",
            capitalUsd: el("capitalUsd").value || "1000",
            slippagePct: el("slippagePct").value || "0.25"
        };
        if (customInrOverride) {
            filters.deltaInrRate = el("deltaInrRate").value || "85";
            filters.bybitInrRate = el("bybitInrRate").value || "87.5";
            filters.sharkInrRate = el("sharkInrRate").value || "89";
            filters.coinswitchInrRate = el("coinswitchInrRate").value || "89.5";
        }
        return filters;
    }

    async function fetchSnapshot() {
        if (snapshotInFlight) return;
        snapshotInFlight = true;
        const f = getFilters();
        const params = new URLSearchParams(f);
        try {
            const res = await fetch(`/api/v1/scanner/snapshot?${params.toString()}`, {
                cache: "no-store"
            });
            if (!res.ok) return;
            const data = await res.json();
            renderSnapshot(data);
        } catch (e) {
            // Silent retry on next tick so UI never hangs
        } finally {
            snapshotInFlight = false;
        }
    }

    function renderSnapshot(data) {
        refreshIntervalSec = data.refreshIntervalSec || 60;
        if (data.inrRates && !customInrOverride) {
            el("deltaInrRate").value = data.inrRates.delta;
            el("bybitInrRate").value = data.inrRates.bybit;
            el("sharkInrRate").value = data.inrRates.shark;
            el("coinswitchInrRate").value = data.inrRates.coinswitch;
        }
        const inrSrc = data.inrRates ? ` · INR: ${data.inrRates.sourceLabel}` : "";
        el("kpiMatched").textContent = fmtInt(data.matchedContracts);
        el("kpiDearer").textContent = fmtInt(data.dearerCount);
        el("kpiShown").textContent = fmtInt(data.quotes.length);
        el("kpiBestEdge").textContent = fmtNum(data.bestNetEdge, 2);
        el("updatedAtText").textContent = `Updated ${data.updatedAtDisplay} · ${data.sourceMode}${inrSrc}`;

        renderOptionsTable(data.quotes);
        renderHedgePairsTable(data.hedgePairs);
        renderQuantityPlansTable(data.quantityPlans);
        renderTickersTable(data.exchangeTickers);
    }

    function riskBadge(status) {
        if (status === "SAFE_ARB" || status === "LOCKED_PROFIT") {
            return `<span class="badge-safe">${status.replace("_", " ")}</span>`;
        }
        if (status === "MARGINAL" || status === "LOW_MARGIN" || status === "LOW_LIQUIDITY") {
            return `<span class="badge-marginal">${status.replace("_", " ")}</span>`;
        }
        return `<span class="badge-avoid">${status.replace("_", " ")}</span>`;
    }

    function renderOptionsTable(quotes) {
        const tbody = el("optionsTableBody");
        if (!quotes || quotes.length === 0) {
            tbody.innerHTML = `<tr><td colspan="18" style="text-align:center;color:#8c98ad;padding:24px;">No contracts match current filters.</td></tr>`;
            return;
        }
        tbody.innerHTML = quotes.map((q) => {
            const cpClass = q.type === "PUT" ? "type-put" : "type-call";
            const cpLabel = q.type === "PUT" ? "Put" : "Call";
            const netClass = q.netEdge >= 0 ? "diff-positive" : "net-negative";
            const netInrClass = q.netEdgeInr >= 0 ? "diff-positive" : "net-negative";
            const fillClass = q.safeFillQty >= q.recommendedQty ? "diff-positive" : "type-put";
            return `<tr>
                <td><strong>${q.asset}</strong></td>
                <td>${q.expiry}</td>
                <td class="num">${fmtInt(q.strike)}</td>
                <td class="${cpClass}">${cpLabel}</td>
                <td class="num">${fmtNum(q.deltaBid)}</td>
                <td class="num">${fmtNum(q.deltaAsk)}</td>
                <td class="num">${fmtNum(q.bybitBid)}</td>
                <td class="num">${fmtNum(q.bybitAsk)}</td>
                <td class="num">${fmtNum(q.sharkBid)}</td>
                <td class="num">${fmtNum(q.coinswitchBid)}</td>
                <td><span class="badge-exchange">${q.buyOn} → ${q.sellOn}</span></td>
                <td class="num"><strong>${fmtNum(q.recommendedQty)} units</strong></td>
                <td class="num">${fmtNum(q.deltaAskSize)} / ${fmtNum(q.bybitBidSize)}</td>
                <td class="num ${fillClass}">${fmtNum(q.safeFillQty)} units</td>
                <td class="num diff-positive">${fmtNum(q.diffUsd)}</td>
                <td class="num diff-positive">${fmtNum(q.diffPct)}%</td>
                <td class="num ${netClass}">${fmtNum(q.netEdge)}</td>
                <td class="num ${netInrClass}">₹${fmtNum(q.netEdgeInr)}</td>
                <td>${riskBadge(q.riskStatus)}</td>
            </tr>`;
        }).join("");
    }

    function renderHedgePairsTable(pairs) {
        const tbody = el("hedgeTableBody");
        if (!tbody) return;
        if (!pairs || pairs.length === 0) {
            tbody.innerHTML = `<tr><td colspan="13" style="text-align:center;color:#8c98ad;padding:20px;">No matched Call+Put pairs for current asset/expiry filters.</td></tr>`;
            return;
        }
        tbody.innerHTML = pairs.map((p) => {
            const netClass = p.lockedNetProfitUsd > 0 ? "diff-positive" : "net-negative";
            const netInrClass = p.lockedNetProfitInr > 0 ? "diff-positive" : "net-negative";
            return `<tr>
                <td><strong>${p.asset}</strong></td>
                <td>${p.expiry}</td>
                <td class="num">${fmtInt(p.strike)}</td>
                <td><span class="badge-exchange">${p.buyExchange} → ${p.sellExchange}</span></td>
                <td class="num">$${fmtNum(p.callBuyAsk)} / $${fmtNum(p.callSellBid)}</td>
                <td class="num">$${fmtNum(p.putBuyAsk)} / $${fmtNum(p.putSellBid)}</td>
                <td class="num">$${fmtNum(p.combinedCostPerUnit)}</td>
                <td class="num"><strong>${fmtNum(p.recommendedUnits, 4)}</strong></td>
                <td class="num">$${fmtNum(p.grossProfitUsd)}</td>
                <td class="num">$${fmtNum(p.feesAndSlippageUsd)}</td>
                <td class="num ${netClass}">$${fmtNum(p.lockedNetProfitUsd)}</td>
                <td class="num ${netInrClass}">₹${fmtNum(p.lockedNetProfitInr)}</td>
                <td class="num ${netClass}">${fmtNum(p.roiPct)}%</td>
                <td>${riskBadge(p.riskStatus)}</td>
            </tr>`;
        }).join("");
    }

    function renderQuantityPlansTable(plans) {
        const tbody = el("qtyTableBody");
        if (!tbody || !plans) return;
        tbody.innerHTML = plans.map((p) => {
            const roleBadge = p.role.startsWith("BUY")
                ? `<span class="badge-safe">${p.role}</span>`
                : `<span class="badge-exchange">${p.role}</span>`;
            const diffSign = p.priceDiffVsDeltaPct >= 0 ? "+" : "";
            return `<tr>
                <td><strong>${p.asset}</strong></td>
                <td>${p.exchangeName}</td>
                <td class="num">₹${fmtNum(p.inrRate)}</td>
                <td class="num">$${fmtNum(p.unitPriceUsd)}</td>
                <td class="num">₹${fmtNum(p.unitPriceInr, 0)}</td>
                <td class="num">${diffSign}${fmtNum(p.priceDiffVsDeltaPct)}%</td>
                <td class="num">$${fmtNum(p.allocatedCapitalUsd)}</td>
                <td class="num"><strong>₹${fmtNum(p.allocatedCapitalInr)}</strong></td>
                <td class="num"><strong>${fmtNum(p.recommendedQty, 4)} ${p.asset}</strong></td>
                <td class="num">${fmtInt(p.deltaLotsEquivalent)} lots</td>
                <td>${roleBadge}</td>
            </tr>`;
        }).join("");
    }

    function renderTickersTable(tickers) {
        const tbody = el("tickersTableBody");
        if (!tickers || tickers.length === 0) return;
        tbody.innerHTML = tickers.map((t) => {
            const chgClass = t.change24hPct >= 0 ? "diff-positive" : "net-negative";
            const sign = t.change24hPct >= 0 ? "+" : "";
            return `<tr>
                <td><strong>${t.asset}</strong></td>
                <td><span class="badge-exchange">${(t.marketType || "PERP").replace("_", " ")}</span></td>
                <td>${t.exchangeName}</td>
                <td class="num"><strong>$${fmtNum(t.spotPrice)}</strong></td>
                <td class="num">$${fmtNum(t.bid)}</td>
                <td class="num">$${fmtNum(t.ask)}</td>
                <td class="num">${fmtNum(t.spreadPct, 3)}%</td>
                <td class="num ${chgClass}">${sign}${fmtNum(t.change24hPct)}%</td>
                <td class="num">$${fmtNum(t.volume24hMillions, 1)}M</td>
                <td class="num">${fmtNum(t.fundingRatePct, 4)}%</td>
                <td><span class="badge-live">${t.status}</span></td>
                <td><a class="trade-link" href="${t.exchangeUrl}" target="_blank" rel="noopener noreferrer">Open ↗</a></td>
            </tr>`;
        }).join("");
    }

    function applyTab(tab) {
        activeTab = tab;
        const showAll = tab === "all";
        el("optionsSection").classList.toggle("hidden", !showAll && tab !== "options");
        el("hedgeSection").classList.toggle("hidden", !showAll && tab !== "hedge");
        el("exchangesSection").classList.toggle("hidden", !showAll && tab !== "exchanges");
        if (el("botSection")) {
            el("botSection").classList.toggle("hidden", !showAll && tab !== "bot");
        }
    }

    async function fetchBotState() {
        if (botInFlight) return;
        botInFlight = true;
        try {
            const authRes = await fetch("/api/v1/scanner/bot/auth/status", {
                cache: "no-store",
                headers: authHeaders()
            });
            if (!authRes.ok) return;
            const auth = await authRes.json();
            const authed = Boolean(auth.authenticated);
            if (el("botLoginBox")) el("botLoginBox").classList.toggle("hidden", authed);
            if (el("botControlPanel")) el("botControlPanel").classList.toggle("hidden", !authed);
            if (!authed) return;

            if (el("botOperatorBadge")) {
                el("botOperatorBadge").textContent = `Operator: ${auth.username}`;
            }
            botPollTick += 1;
            const stateRes = await fetch("/api/v1/scanner/bot/state", { cache: "no-store", headers: authHeaders() });
            if (stateRes.ok) renderBotState(await stateRes.json());
            if (botPollTick % 5 === 1) {
                const auditRes = await fetch("/api/v1/scanner/audit/logs", { cache: "no-store", headers: authHeaders() });
                if (auditRes.ok) renderAuditLogs(await auditRes.json());
            }
        } catch (e) { } finally {
            botInFlight = false;
        }
    }

    function renderAuditLogs(logs) {
        const tbody = el("auditLogsBody");
        if (!tbody) return;
        if (!logs || logs.length === 0) {
            tbody.innerHTML = `<tr><td colspan="6" style="text-align:center;color:#8c98ad;padding:14px;">No audit events recorded yet.</td></tr>`;
            return;
        }
        tbody.innerHTML = logs.map((l) => {
            const evClass = l.eventType.includes("FAIL") || l.eventType.includes("LOCK") || l.eventType.includes("STOP")
                ? "badge-avoid"
                : (l.eventType.includes("LOGIN_SUCCESS") || l.eventType.includes("START") ? "badge-safe" : "badge-exchange");
            return `<tr>
                <td>${l.timestampIst}</td>
                <td><strong>${l.username}</strong></td>
                <td><span class="${evClass}">${l.eventType}</span></td>
                <td>${l.ipAddress}</td>
                <td>${l.location || "Unknown"}</td>
                <td>${l.details}</td>
            </tr>`;
        }).join("");
    }

    function renderBotState(state) {
        if (!state || !el("botStatusBadge")) return;
        const badge = el("botStatusBadge");
        badge.textContent = state.active ? "BOT ACTIVE" : "BOT STOPPED";
        badge.className = state.active ? "badge-safe" : "badge-marginal";
        el("botModeBadge").textContent = `MODE: ${state.mode}`;
        if (el("botWalletBadge")) {
            el("botWalletBadge").textContent = `Wallet: $${fmtNum(state.walletBalanceUsd)} (₹${fmtNum(state.walletBalanceInr)})`;
        }
        el("botPnlBadge").textContent =
            `Realized PnL: $${fmtNum(state.totalRealizedPnlUsd)} / ₹${fmtNum(state.totalRealizedPnlInr)} (W:${state.winCount} L:${state.lossCount})`;
        if (el("botGrossProfit")) {
            el("botGrossProfit").textContent = `+$${fmtNum(state.totalGrossProfitUsd)} (₹${fmtNum(state.totalGrossProfitInr)})`;
        }
        if (el("botGrossLoss")) {
            el("botGrossLoss").textContent = `-$${fmtNum(state.totalGrossLossUsd)} (₹${fmtNum(state.totalGrossLossInr)})`;
        }
        if (el("botNetPnl")) {
            const netEl = el("botNetPnl");
            netEl.textContent = `$${fmtNum(state.totalRealizedPnlUsd)} (₹${fmtNum(state.totalRealizedPnlInr)})`;
            netEl.className = `kpi-value ${state.totalRealizedPnlUsd >= 0 ? "diff-positive" : "type-put"}`;
        }
        if (el("botWinRate")) {
            el("botWinRate").textContent = `${fmtNum(state.winRatePct, 1)}% (${state.winCount}W / ${state.lossCount}L)`;
        }
        if (el("botLossShield")) {
            el("botLossShield").textContent = `Min ${fmtNum(state.effectiveMinDiffPct, 1)}% · ${state.lossCooldownCount} Cooldown`;
        }
        el("botLastMsg").textContent = state.lastActionMessage || "";

        if (el("botActivityLogList") && state.activityLog && state.activityLog.length > 0) {
            el("botActivityLogList").innerHTML = state.activityLog
                .map((line) => `<div>${line}</div>`)
                .join("");
        }

        const all = [...(state.openPositions || []), ...(state.closedPositions || [])];
        const tbody = el("botPositionsBody");
        if (all.length === 0) {
            tbody.innerHTML = `<tr><td colspan="11" style="text-align:center;color:#8c98ad;padding:16px;">No auto-trades yet. Click "Start Auto-Bot" in Paper Mode to test automatic entry & profit booking (works from $5+ wallet).</td></tr>`;
            return;
        }
        tbody.innerHTML = all.map((p) => {
            const pnlClass = p.unrealizedPnlUsd >= 0 ? "diff-positive" : "net-negative";
            const statusBadge = p.status === "OPEN"
                ? `<span class="badge-live">OPEN</span>`
                : `<span class="badge-safe">${p.closeReason || "CLOSED"}</span>`;
            const ts = p.status === "OPEN" ? p.openedAt : p.closedAt;
            return `<tr>
                <td><strong>#${p.id}</strong></td>
                <td><span class="badge-exchange">${p.mode}</span></td>
                <td>${p.asset} ${p.expiry} ${fmtInt(p.strike)} ${p.type}</td>
                <td>${p.buyExchange} → ${p.sellExchange}</td>
                <td class="num">${fmtNum(p.qty, 4)}</td>
                <td class="num">$${fmtNum(p.entryCostUsd)}</td>
                <td class="num diff-positive">+$${fmtNum(p.targetProfitUsd)}</td>
                <td class="num ${pnlClass}">$${fmtNum(p.unrealizedPnlUsd)}</td>
                <td class="num ${pnlClass}">₹${fmtNum(p.unrealizedPnlInr)}</td>
                <td>${statusBadge}</td>
                <td>${ts}</td>
            </tr>`;
        }).join("");
    }

    function setupBotListeners() {
        const postBot = async (url) => {
            const res = await fetch(url, { method: "POST", headers: authHeaders() });
            if (res.status === 401) {
                botJwtToken = null;
                fetchBotState();
                return;
            }
            if (res.ok) {
                renderBotState(await res.json());
                const auditRes = await fetch("/api/v1/scanner/audit/logs", {
                    cache: "no-store",
                    headers: authHeaders()
                });
                if (auditRes.ok) renderAuditLogs(await auditRes.json());
            }
        };
        if (el("showLoginTabBtn") && el("showRegisterTabBtn")) {
            el("showLoginTabBtn").addEventListener("click", () => {
                el("showLoginTabBtn").classList.add("active");
                el("showRegisterTabBtn").classList.remove("active");
                el("botLoginForm").classList.remove("hidden");
                el("botRegisterForm").classList.add("hidden");
                el("botLoginError").textContent = "";
            });
            el("showRegisterTabBtn").addEventListener("click", () => {
                el("showRegisterTabBtn").classList.add("active");
                el("showLoginTabBtn").classList.remove("active");
                el("botRegisterForm").classList.remove("hidden");
                el("botLoginForm").classList.add("hidden");
                el("botLoginError").textContent = "";
            });
        }
        if (el("regMobile")) {
            el("regMobile").addEventListener("input", () => {
                el("regMobile").value = el("regMobile").value.replace(/\D/g, "").slice(0, 10);
            });
        }
        if (el("botRegisterBtn")) {
            el("botRegisterBtn").addEventListener("click", async () => {
                el("botLoginError").textContent = "";
                const mobile = el("regMobile").value.replace(/\D/g, "");
                if (mobile.length !== 10) {
                    el("botLoginError").textContent = "Mobile number must be exactly 10 digits";
                    return;
                }
                const res = await fetch("/api/v1/scanner/bot/auth/register", {
                    method: "POST",
                    headers: { "Content-Type": "application/x-www-form-urlencoded" },
                    body: new URLSearchParams({
                        name: el("regName") ? el("regName").value.trim() : "",
                        username: el("regUsername").value.trim(),
                        email: el("regEmail").value.trim(),
                        mobileNumber: el("regMobile").value.trim(),
                        password: el("regPassword").value
                    })
                });
                const data = await res.json();
                if (!res.ok || !data.authenticated) {
                    el("botLoginError").textContent = data.message || "Account creation failed";
                    return;
                }
                botJwtToken = data.token || null;
                el("regPassword").value = "";
                await fetchBotState();
            });
        }
        if (el("botLoginBtn")) {
            el("botLoginBtn").addEventListener("click", async () => {
                const id = el("botLoginUser").value.trim();
                const p = el("botLoginPass").value;
                el("botLoginError").textContent = "";
                const res = await fetch("/api/v1/scanner/bot/auth/login", {
                    method: "POST",
                    headers: { "Content-Type": "application/x-www-form-urlencoded" },
                    body: new URLSearchParams({ identifier: id, password: p })
                });
                const data = await res.json();
                if (!res.ok || !data.authenticated) {
                    el("botLoginError").textContent = data.message || "Login failed";
                    return;
                }
                botJwtToken = data.token || null;
                el("botLoginPass").value = "";
                await fetchBotState();
            });
        }
        document.querySelectorAll(".toggle-pass-btn").forEach((btn) => {
            btn.addEventListener("click", () => {
                const input = el(btn.dataset.target);
                if (!input) return;
                const showing = input.type === "text";
                input.type = showing ? "password" : "text";
                btn.setAttribute("aria-label", showing ? "Show password" : "Hide password");
                btn.innerHTML = showing
                    ? `<svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8z"></path><circle cx="12" cy="12" r="3"></circle></svg>`
                    : `<svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M17.94 17.94A10.07 10.07 0 0 1 12 20c-7 0-11-8-11-8a18.45 18.45 0 0 1 5.06-5.94M9.9 4.24A9.12 9.12 0 0 1 12 4c7 0 11 8 11 8a18.5 18.5 0 0 1-2.16 3.19m-6.72-1.07a3 3 0 1 1-4.24-4.24"></path><line x1="1" y1="1" x2="23" y2="23"></line></svg>`;
            });
        });

        if (el("botLogoutBtn")) {
            el("botLogoutBtn").addEventListener("click", async () => {
                await fetch("/api/v1/scanner/bot/auth/logout", { method: "POST", headers: authHeaders() });
                botJwtToken = null;
                await fetchBotState();
            });
        }
        if (el("botStartBtn")) el("botStartBtn").addEventListener("click", () => postBot("/api/v1/scanner/bot/start"));
        if (el("botStopBtn")) el("botStopBtn").addEventListener("click", () => postBot("/api/v1/scanner/bot/stop"));
        if (el("botCloseAllBtn")) el("botCloseAllBtn").addEventListener("click", () => postBot("/api/v1/scanner/bot/close-all"));
        if (el("botModePaperBtn")) el("botModePaperBtn").addEventListener("click", () => postBot("/api/v1/scanner/bot/mode?mode=PAPER"));
        if (el("botModeLiveBtn")) el("botModeLiveBtn").addEventListener("click", () => postBot("/api/v1/scanner/bot/mode?mode=LIVE"));
        if (el("botSaveCfgBtn")) {
            el("botSaveCfgBtn").addEventListener("click", () => {
                const params = new URLSearchParams({
                    walletBalanceUsd: el("botWalletUsd").value || "10",
                    maxCapitalPerTradeUsd: el("botMaxCap").value || "10",
                    minNetEdgeUsd: el("botMinEdge").value || "0.5",
                    takeProfitPct: el("botTakeProfit").value || "60",
                    maxLossUsd: el("botMaxLoss").value || "2.5",
                    maxOpenPositions: el("botMaxPos").value || "3"
                });
                postBot(`/api/v1/scanner/bot/config?${params.toString()}`);
            });
        }
    }


    function toggleRegisterPassword() {
        const password = document.getElementById("regPassword");
        const icon = document.getElementById("regPasswordIcon");

        if (password.type === "password") {
            password.type = "text";
            icon.classList.replace("fa-eye", "fa-eye-slash");
        } else {
            password.type = "password";
            icon.classList.replace("fa-eye-slash", "fa-eye");
        }
    }


    function toggleLoginPassword() {
        const password = document.getElementById("botLoginPass");
        const icon = document.getElementById("botLoginPasswordIcon");

        if (password.type === "password") {
            password.type = "text";
            icon.classList.replace("fa-eye", "fa-eye-slash");
        } else {
            password.type = "password";
            icon.classList.replace("fa-eye-slash", "fa-eye");
        }
    }

    function setupListeners() {
        ["assetFilter", "expiryFilter", "typeFilter", "sortFilter"].forEach((id) => {
            el(id).addEventListener("change", fetchSnapshot);
        });
        ["minDiffUsd", "minDiffPct", "minPriceUsd", "capitalUsd", "slippagePct"].forEach((id) => {
            el(id).addEventListener("input", fetchSnapshot);
        });
        ["deltaInrRate", "bybitInrRate", "sharkInrRate", "coinswitchInrRate"].forEach((id) => {
            el(id).addEventListener("input", () => {
                customInrOverride = true;
                fetchSnapshot();
            });
        });

        const pauseBtn = el("pauseBtn");
        pauseBtn.addEventListener("click", () => {
            isPaused = !isPaused;
            pauseBtn.textContent = isPaused ? "Resume" : "Pause";
            pauseBtn.classList.toggle("paused", isPaused);
            if (!isPaused) {
                countdown = refreshIntervalSec;
                fetchSnapshot();
            }
        });

        const refreshNowBtn = el("refreshNowBtn");
        if (refreshNowBtn) {
            refreshNowBtn.addEventListener("click", async () => {
                refreshNowBtn.disabled = true;
                refreshNowBtn.textContent = "Refreshing...";
                try {
                    await fetch("/api/v1/scanner/refresh", { method: "POST" });
                    await fetchSnapshot();
                    countdown = refreshIntervalSec;
                } finally {
                    refreshNowBtn.disabled = false;
                    refreshNowBtn.textContent = "Refresh Now";
                }
            });
        }

        document.querySelectorAll(".tab-btn[data-tab]").forEach((btn) => {
            btn.addEventListener("click", () => {
                document.querySelectorAll(".tab-btn[data-tab]").forEach((b) => b.classList.remove("active"));
                btn.classList.add("active");
                applyTab(btn.dataset.tab);
            });
        });
    }

    function startTimer() {
        setInterval(() => {
            if (isPaused) {
                el("kpiRefresh").textContent = "Paused";
                return;
            }
            countdown -= 1;
            if (countdown <= 0) {
                countdown = refreshIntervalSec;
                fetchSnapshot();
            }
            el("kpiRefresh").textContent = `${countdown}s`;
        }, 1000);
    }


    function startKeepAlivePing() {
        const badge = el("keepAliveBadge");
        const doPing = async () => {
            try {
                const res = await fetch("/api/v1/scanner/ping", { cache: "no-store" });
                if (res.ok) {
                    const data = await res.json();
                    if (badge) {
                        badge.textContent = `Keep-Alive 5s: ${data.status} (${data.uptimeSeconds}s)`;
                        badge.className = "badge-live";
                    }
                }
            } catch (e) {
                if (badge) {
                    badge.textContent = "Keep-Alive 5s: RETRYING";
                    badge.className = "badge-marginal";
                }
            }
        };
        setInterval(doPing, 5000);
    }

    document.addEventListener("DOMContentLoaded", () => {
        const refreshEl = el("kpiRefresh");
        if (refreshEl && refreshEl.dataset.refreshSec) {
            const sec = parseInt(refreshEl.dataset.refreshSec, 10);
            if (!Number.isNaN(sec) && sec > 0) {
                refreshIntervalSec = sec;
                countdown = sec;
            }
        }
        setupListeners();
        setupBotListeners();
        fetchBotState();
        startTimer();
        startKeepAlivePing();
        setInterval(fetchBotState, 1000);
    });
})();
