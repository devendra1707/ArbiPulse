# ArbiPulse — Options, Futures & INR Cross-Exchange Scanner

**ArbiPulse** is a production-ready, non-blocking **Spring Boot 3 (Spring MVC + Thymeleaf + Java 17)** web application that scans real-time options, perpetual futures, expiry futures, and spot prices across **Delta Exchange India**, **Bybit**, **Shark Exchange**, and **CoinSwitch** — with live per-exchange `1$ = ₹INR` conversion, orderbook depth checks, and delta-neutral quantity sizing.

---

## Key Features

- **Instant Page Load (Zero Hang-Up):**
  - `GET /` renders immediately from an in-memory `AtomicReference<ScannerSnapshot>` cache (`< 10ms`) without blocking on external HTTP calls.
  - Background `@Scheduled` worker fetches live exchange feeds asynchronously in parallel with strict `3s` connect / `5s` read timeouts and graceful fallback.
- **Multi-Exchange Coverage:**
  - **Delta Exchange India**, **Bybit**, **Shark Exchange**, and **CoinSwitch** — with direct trade links and dynamic **`Create Account`** referral links.
- **Automatic 1-Minute Market Refresh + Manual Refresh:**
  - Auto-refreshes live market data every **60 seconds** (`scanner.refresh-interval-ms: 60000`).
  - Both the in-app **Refresh Now** button (`POST /api/v1/scanner/refresh`) and browser reload (`F5`) trigger fresh data pulls.
- **5-Second Keep-Alive Ping (Render Free-Tier Ready):**
  - Backend self-ping scheduler (`KeepAliveScheduler`) + frontend browser heartbeat hit `GET /api/v1/scanner/ping` every **5 seconds** to help keep free-tier cloud services awake.
- **Live Per-Exchange `1$ = ₹INR` Normalization:**
  - Tracks live USD/INR and Indian USDT/INR rates for each exchange (e.g., Delta `₹85`, Bybit P2P/Spot, CoinSwitch, Shark) and calculates true **Net (₹ INR)** profit and **Capital (₹ INR)** required.
  - Supports live manual rate overrides in the filter bar.
- **Orderbook Depth & Low-Loss Guardrails:**
  - Displays **Depth (Buy/Sell)** (`bid1Size` / `ask_size`) and **Max Safe Fill** on every contract.
  - Automatically flags rows as **`SAFE ARB`**, **`MARGINAL`**, **`LOW LIQUIDITY`**, or **`AVOID`**.
- **Call + Put Locked-Profit Hedge Matrix & Exact Quantity Sizing:**
  - Computes exact **Buy / Sell Qty** per exchange with a **30% margin safety buffer** to prevent liquidation and directional mismatch.
- **Responsive Sticky Header & Production Footer:**
  - Fixed glassmorphic top header and responsive mobile/tablet/desktop layout with genuine location, dynamic copyright year, and risk disclaimer.

---

## How the Application Works (Architecture)

```text
Browser (Thymeleaf + vanilla JS)
   │
   ├── GET /                          ──► ScannerController (instant <10ms from AtomicReference cache)
   ├── GET /api/v1/scanner/snapshot   ──► ScannerApiController (filtered quotes, hedge pairs, qty plans, INR rates)
   ├── POST /api/v1/scanner/refresh   ──► MarketScannerService.refreshNowAndGet() (on-demand live fetch)
   ├── GET /api/v1/scanner/ping       ──► KeepAliveScheduler (5-second heartbeat for Render)
   │
   └── Background @Scheduled Tasks (MarketScannerService + ExchangeFeedClient)
         ├── Delta Exchange India API (/v2/tickers, /v2/assets)
         ├── Bybit V5 Public API (/v5/market/tickers, P2P USDT/INR)
         ├── Shark Exchange & CoinSwitch Probes + Indian USDT/INR Ticker
         └── Open FX Rate API (USD -> INR)
```

---

## Core Trading Use Cases

### Use Case 1: Single Option Cross-Exchange Arbitrage (`Options Cross Scanner`)
1. Filter by **Asset** (`BTC`, `ETH`, `XAUT`), **Expiry**, **Type** (`Calls` / `Puts`), and set **Min diff ($)** (recommended `>= $5` to avoid small-spread fee traps).
2. Look for rows marked **`SAFE ARB`** where **`Max Safe Fill >= Buy / Sell Qty`** (green).
3. Buy the option on the cheaper exchange (`Delta ask`) and simultaneously Sell/Short the **exact same Strike, Expiry, Type, and Quantity** on the dearer exchange (`Bybit bid` / `Shark bid`).
4. Check **`Net (₹ INR)`** to confirm profit after each exchange's `1$ = ₹INR` rate and fees.

### Use Case 2: Call + Put Delta-Neutral Hedge (`Call + Put Locked-Profit Hedge Matrix`)
- **Important:** Simply buying a Put on Delta and buying a Call on Shark is a volatility bet (it can lose money in a flat market due to time decay).
- To **lock profit regardless of market direction**, the Hedge Matrix pairs **Call + Put** at the same Strike & Expiry:
  - Buy Call + Put on the cheaper exchange (`Delta`)
  - Sell Call + Put (same quantity) on the dearer exchange (`Bybit`)
- Both directional movement and time decay cancel out, locking **`Locked Net ($)`** and **`Locked Net (₹ INR)`**.

### Use Case 3: Cross-Exchange INR & Quantity Planning
1. Enter your **Capital ($)** (e.g., `$1000`) and **Slippage (%)** (e.g., `0.25%`).
2. Review the **Cross-Exchange Exact Quantity Sizing** table to see:
   - Exact **1$ Rate (₹)** per exchange
   - Exact **Capital (₹ INR)** needed on each exchange
   - **Exact Qty to Trade** & **Delta Lots (0.001)** so both legs match 1:1.

---

## Low-Loss Risk Rules (Must Follow)
1. **Only trade `SAFE ARB` / `LOCKED PROFIT` rows** — never trade `AVOID` or `LOW LIQUIDITY` rows.
2. **Verify `Depth (Buy/Sell)` and `Max Safe Fill`** — never place an order larger than top-of-book depth without checking the exchange orderbook.
3. **Match exact quantities** on both Buy and Sell legs.
4. **Keep 30%+ margin buffer** on the short/sell exchange to avoid liquidation during sudden price spikes.

---

## Configuration & Dynamic Referral Codes

Edit [`src/main/resources/application.yml`](src/main/resources/application.yml) or set environment variables on Render:

| Environment Variable | Default | Purpose |
| :--- | :--- | :--- |
| `PORT` | `8080` | Server HTTP port |
| `RENDER_EXTERNAL_URL` | `http://localhost:8080` | Public URL used by 5s Keep-Alive ping |
| `KEEP_ALIVE_URL` | `${RENDER_EXTERNAL_URL}` | Custom Keep-Alive ping target URL |
| `DELTA_REFERRAL_CODE` | `ARBIPULSE_DELTA` | Your Delta Exchange referral code |
| `BYBIT_REFERRAL_CODE` | `ARBIPULSE_BYBIT` | Your Bybit referral code |
| `SHARK_REFERRAL_CODE` | `ARBIPULSE_SHARK` | Your Shark Exchange referral code |
| `COINSWITCH_REFERRAL_CODE` | `ARBIPULSE_CS` | Your CoinSwitch referral code |

---

## Build, Test & Run Locally

### Prerequisites
- **Java 17** (or newer)
- **Maven 3.8+**

### Commands
```bash
# Run unit & integration tests and build executable JAR
mvn clean test package

# Start the application
java -jar target/options-cross-scanner-1.0.0.jar
```

Open **`http://localhost:8080`** in your browser.

---

## REST API Reference

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/` | Main Thymeleaf dashboard (instant non-blocking load) |
| `GET` | `/api/v1/scanner/snapshot` | Live filtered quotes, hedge pairs, quantity plans, tickers & INR rates |
| `POST` | `/api/v1/scanner/refresh` | Trigger immediate live refresh across all exchanges |
| `GET` | `/api/v1/scanner/exchanges` | Exchange URLs, dynamic referral signup links, and latency |
| `GET` | `/api/v1/scanner/ping` | Lightweight 5s keep-alive endpoint (`{"status":"ALIVE"}`) |
| `GET` | `/api/v1/scanner/keep-alive` | Keep-alive ping statistics (`totalPings`, `successPings`, `uptimeSeconds`) |
| `GET` | `/api/v1/scanner/health` | Application health and feed source mode |

---

## Deploying on Render (Docker — Recommended)

1. Push this repository (including [`Dockerfile`](Dockerfile) and [`.dockerignore`](.dockerignore)) to GitHub (`devendraf101/ArbiPulse`).
2. In Render **New Web Service**:
   - **Language:** `Docker`
   - **Branch:** `main`
   - **Dockerfile Path:** `./Dockerfile` (default)
   - **Health Check Path (optional):** `/api/v1/scanner/ping`
3. Add your referral code environment variables (`DELTA_REFERRAL_CODE`, `BYBIT_REFERRAL_CODE`, `SHARK_REFERRAL_CODE`, `COINSWITCH_REFERRAL_CODE`) in Render's **Environment** tab.
4. Click **Deploy Web Service**. The container is tuned with `-XX:MaxRAMPercentage=75.0` to run smoothly within Render's 512 MB Free Tier.
5. *(Optional)* Add an external monitor (e.g., UptimeRobot / cron-job.org) pointing to `https://<your-app>.onrender.com/api/v1/scanner/ping` so the service stays awake even when no browser tabs are open.
