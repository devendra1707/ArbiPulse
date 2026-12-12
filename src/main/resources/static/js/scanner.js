(() => {
    let isPaused = false;
    let refreshIntervalSec = 60;
    let countdown = 60;
    let activeTab = "all";
    let customInrOverride = false;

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

        document.querySelectorAll(".tab-btn").forEach((btn) => {
            btn.addEventListener("click", () => {
                document.querySelectorAll(".tab-btn").forEach((b) => b.classList.remove("active"));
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
        startTimer();
        startKeepAlivePing();
    });
})();
