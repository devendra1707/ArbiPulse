# ArbiPulse — Options, Futures & INR Cross-Exchange Scanner + Auto-Trade Bot

**ArbiPulse** is a production-ready, non-blocking **Spring Boot 3 (Spring MVC + Thymeleaf + Spring Security JWT + PostgreSQL + Flyway + Java 17)** web application that scans real-time options, perpetual futures, expiry futures, and spot prices across **Delta Exchange India**, **Bybit**, **Shark Exchange**, and **CoinSwitch** — with live per-exchange `1$ = ₹INR` conversion, orderbook depth checks, delta-neutral quantity sizing, and an authenticated **Paper / Live Auto-Trade Bot**.

---

## Key Features

- **Instant Page Load (Zero Hang-Up) & 1-Second Auto-Refresh:**
  - `GET /` renders immediately from an in-memory `AtomicReference<ScannerSnapshot>` cache (`< 10ms`) without blocking on external HTTP calls.
  - Refreshes live market data and UI every **1 second** (`scanner.refresh-interval-ms: 1000`), while background exchange HTTP polls run asynchronously.
  - Both the in-app **Refresh Now** button (`POST /api/v1/scanner/refresh`) and browser reload (`F5`) trigger fresh data pulls.
- **IST (`Asia/Kolkata`) Timezone Everywhere:**
  - All timestamps (`Updated` date/time, trade open/close times, and security audit logs) run in **IST** (`APP_TIMEZONE=Asia/Kolkata`), even on UTC cloud servers like Render.
- **5-Second Keep-Alive Ping (Render Free-Tier Ready):**
  - Backend self-ping scheduler (`KeepAliveScheduler`) + frontend browser heartbeat hit `GET /api/v1/scanner/ping` every **5 seconds** to help keep free-tier cloud services awake.
- **Multi-Exchange Coverage & Dynamic Referral Links:**
  - **Delta Exchange India**, **Bybit**, **Shark Exchange**, and **CoinSwitch** — with direct trade links and dynamic **`Create Account`** referral links in the sticky responsive header and production footer.
  - Automatically falls back to **Deribit Public Options API** (`BTC` & `ETH`) if Bybit is geo-blocked on US cloud regions.
- **Live Per-Exchange `1$ = ₹INR` Normalization & Orderbook Depth:**
  - Tracks live USD/INR, Bybit P2P USDT/INR, and Indian exchange USDT/INR rates; computes true **Net (₹ INR)** and **Capital (₹ INR)**.
  - Displays **Depth (Buy/Sell)** and **Max Safe Fill**, flagging rows as **`SAFE ARB`**, **`MARGINAL`**, **`LOW LIQUIDITY`**, or **`AVOID`**.
- **Auto-Trade Bot ($1–$5 Small-Wallet Ready + Adaptive Loss-Shield):**
  - **Paper Mode (Default):** Runs on 100% pure live market bid/ask Mark-to-Market PnL (zero hardcoded ticks, zero default profit) so you can observe real market behavior.
  - **Live Mode:** Signed HMAC-SHA256 orders for **Delta Exchange India** and **Bybit V5** with **atomic rollback** if Leg 2 fails.
  - **Live Profit vs Loss Breakdown:** Displays Total Profit, Total Loss, Net PnL, Win Rate %, and Loss-Shield status.
  - **Adaptive Loss-Shield:** Places losing contracts in a **10-minute cooldown** and tightens `Min Diff %` (`+2%` per loss).
  - **Kill-Switch & Close All:** Clicking **Stop (Kill-Switch)** or **Close All Positions** immediately closes every open trade.
- **Bot-Only Spring Security + HS256 JWT + PostgreSQL + Flyway:**
  - **Public Market Dashboard (`GET /`) remains 100% open without login.**
  - **Auto-Trade Bot & Security Audit Logs** require **JWT authentication** (`Authorization: Bearer <token>` or `ARBIPULSE_JWT` `HttpOnly; SameSite=Lax` cookie).
  - Supports **Create Account** (`username`, `email`, `mobileNumber`, `password`) and **Login** via **Username, Mobile Number, or Email + Password** with **BCrypt (strength 12)** and **5-attempt brute-force lockout**.
  - **Flyway Migrations (`V1__init_and_upgrade_schema.sql`)** + Hibernate `ddl-auto: validate` safely manage `bot_users`, `security_audit_logs`, and `trade_executions`.

---

## Architecture Overview

```text
Browser (Thymeleaf + vanilla JS)
   │
   ├── GET /                             ──► Public Dashboard (instant <10ms, zero login required)
   ├── GET /api/v1/scanner/snapshot      ──► Live BTC/ETH/XAUT quotes, hedge pairs, qty plans, INR rates
   ├── GET /api/v1/scanner/ping          ──► 5s Keep-Alive heartbeat
   │
   ├── POST /api/v1/scanner/bot/auth/*   ──► Register / Login (Username|Mobile|Email) / Logout (HS256 JWT + BCrypt)
   ├── /api/v1/scanner/bot/**            ──► JWT-Protected Auto-Trade Bot Controls & Live/Paper Execution
   └── /api/v1/scanner/audit/**          ──► JWT-Protected Security Audit & Login/Logout History (IP, Location, IST)
         │
         └── PostgreSQL + Flyway (bot_users, security_audit_logs, trade_executions)
```

---

## Configuration & Environment Variables

Edit [`src/main/resources/application.yml`](src/main/resources/application.yml) or set environment variables on Render:

| Environment Variable | Default | Purpose |
| :--- | :--- | :--- |
| `PORT` | `8080` | Server HTTP port |
| `APP_TIMEZONE` | `Asia/Kolkata` | Application timezone (IST) |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://localhost:5432/arbipulse` | PostgreSQL JDBC URL |
| `SPRING_DATASOURCE_USERNAME` | `postgres` | Database username |
| `SPRING_DATASOURCE_PASSWORD` | `root` | Database password |
| `BOT_ADMIN_USER` / `BOT_ADMIN_PASS` | `admin` / `ArbiPulse@2026` | Default operator credentials |
| `JWT_SECRET` | *(configured default)* | HS256 JWT signing secret (min 32 chars in prod) |
| `TRADING_MODE` | `PAPER` | `PAPER` (testing) or `LIVE` |
| `DELTA_API_KEY` / `DELTA_API_SECRET` | *(empty)* | Delta Exchange India API credentials |
| `BYBIT_API_KEY` / `BYBIT_API_SECRET` | *(empty)* | Bybit V5 API credentials |
| `SHARK_API_KEY` / `SHARK_API_SECRET` | *(empty)* | Shark Exchange API credentials |
| `COINSWITCH_API_KEY` / `COINSWITCH_API_SECRET` | *(empty)* | CoinSwitch API credentials |
| `DELTA_REFERRAL_CODE`, `BYBIT_REFERRAL_CODE`, `SHARK_REFERRAL_CODE`, `COINSWITCH_REFERRAL_CODE` | `ARBIPULSE_*` | Dynamic exchange referral codes |
| `RENDER_EXTERNAL_URL` | `http://localhost:8080` | Target URL for 5s Keep-Alive ping |

---

## Build, Test & Run Locally

### Prerequisites
- **Java 17** (or newer)
- **Maven 3.8+**
- **PostgreSQL** (`CREATE DATABASE arbipulse;`)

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

| Method | Endpoint | Auth | Description |
| :--- | :--- | :--- | :--- |
| `GET` | `/` | Public | Main Thymeleaf dashboard |
| `GET` | `/api/v1/scanner/snapshot` | Public | Live filtered quotes, hedge pairs, qty plans, tickers & INR rates |
| `POST` | `/api/v1/scanner/refresh` | Public | Trigger immediate live refresh across all exchanges |
| `GET` | `/api/v1/scanner/exchanges` | Public | Exchange URLs, dynamic referral signup links, and latency |
| `GET` | `/api/v1/scanner/ping` | Public | Lightweight 5s keep-alive endpoint (`{"status":"ALIVE"}`) |
| `GET` | `/api/v1/scanner/keep-alive` | Public | Keep-alive ping statistics |
| `GET` | `/api/v1/scanner/health` | Public | Application health and feed source mode |
| `POST` | `/api/v1/scanner/bot/auth/register` | Public | Create operator account (`username`, `email`, `mobileNumber`, `password`) + issue JWT |
| `POST` | `/api/v1/scanner/bot/auth/login` | Public | Login via `identifier` (Username / Mobile / Email) + `password` + issue JWT |
| `GET` | `/api/v1/scanner/bot/auth/status` | Public | Current JWT authentication status |
| `POST` | `/api/v1/scanner/bot/auth/logout` | JWT | Revoke JWT token, clear cookie & log `LOGOUT` |
| `GET` | `/api/v1/scanner/bot/state` | JWT | Bot state, wallet, open/closed trades, PnL & Loss-Shield status |
| `POST` | `/api/v1/scanner/bot/start` | JWT | Start Auto-Trade Bot |
| `POST` | `/api/v1/scanner/bot/stop` | JWT | Kill-Switch: Stop bot & close all open trades |
| `POST` | `/api/v1/scanner/bot/close-all` | JWT | Immediately close all open positions |
| `POST` | `/api/v1/scanner/bot/mode` | JWT | Switch between `PAPER` and `LIVE` |
| `POST` | `/api/v1/scanner/bot/config` | JWT | Update wallet, max/trade, min edge, take-profit & max-loss |
| `GET` | `/api/v1/scanner/audit/logs` | JWT | Filterable security audit logs (`username`, `eventType`, `ipAddress`) |
| `GET` | `/api/v1/scanner/audit/auth-history` | JWT | Login / Logout / Failed-attempt history with IP, Location & IST time |

---

## Deploying on Render (Docker)

1. Push this repository (including [`Dockerfile`](Dockerfile) and [`.dockerignore`](.dockerignore)) to GitHub (`main` branch).
2. In Render **New Web Service**:
   - **Language:** `Docker`
   - **Dockerfile Path:** `./Dockerfile`
   - **Health Check Path:** `/api/v1/scanner/ping`
3. Add a Render PostgreSQL database and set `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`, `JWT_SECRET`, `BOT_ADMIN_PASS`, and your referral/exchange env vars in Render's **Environment** tab.
4. Click **Deploy Web Service**.
