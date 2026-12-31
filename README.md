# Flyck — Quick-Commerce Grocery Platform

**Flyck** is a full-stack quick-commerce (10-minute grocery) platform: an Apple-minimalist React storefront for customers, a live picker/rider/admin operations cockpit, a Spring Boot 4.2 (Java 21) API backed by PostgreSQL 16 + pgvector and Redis 7, and an AI support agent with policy RAG, safe tools, and photo-claim forensics — all running in a local-first demo / academic deployment.

> Built as a C-DAC academic project. Catalog data, prices and stock are illustrative; invoices display `DEMO GSTIN` and are not tax filing documents. See [Honest scope & caveats](#honest-scope--caveats).

---

## System Architecture

```mermaid
flowchart LR
    subgraph Client["Browser (React 19 + TypeScript + Vite 8 + Tailwind 4)"]
        CUST["Customer Storefront<br/>catalog, cart, checkout, support drawer"]
        PICK["Picker App<br/>manifest, pack photos"]
        RIDER["Rider App<br/>pickup, OTP delivery, proof"]
        ADMIN["Admin Control Center<br/>ops metrics, POs, support queue, markdowns"]
    end

    subgraph Edge["Nginx (non-root, unprivileged 1.27)"]
        NGINX["Static SPA + CSP headers<br/>/api/ reverse proxy<br/>/ws/ STOMP upgrade"]
    end

    subgraph API["Spring Boot 4.2 · Java 21"]
        SEC["Spring Security + JWT<br/>CSP, rate limiter, OTP lock (Redis Lua)"]
        CAT["Catalog & Weight-Aware Search<br/>PgVector culinary search + lexical gate"]
        CART["Cart, Pricing Engine & Promos<br/>FEFO batch pricing, clearance markdown"]
        INV["Inventory & Replenishment<br/>FEFO batches, reservations, PO/GRN, restock alerts"]
        ORD["Orders, Checkout & GST Invoice<br/>PDF via PDFBox"]
        PAY["Payments & Refunds<br/>Razorpay Test Mode, raw-body HMAC webhooks, 3-phase refunds"]
        SUP["AI Support Agent<br/>pgvector policy RAG, tools, guardrails, fallback"]
        MET["Actuator + Micrometer<br/>/actuator/prometheus + custom Flyck metrics"]
    end

    subgraph Data["Data & Storage"]
        PG[("PostgreSQL 16<br/>pgvector + Flyway V1→V12")]
        RD[("Redis 7<br/>holds, idempotency, rate limits, OTP locks")]
        MED["Media Storage<br/>local dev adapter / Cloudflare R2"]
    end

    subgraph Obs["Optional monitoring profile"]
        PROM["Prometheus"]
        GRAF["Grafana<br/>pre-provisioned dashboard"]
    end

    CUST --> NGINX
    PICK --> NGINX
    RIDER --> NGINX
    ADMIN --> NGINX
    NGINX --> SEC --> API
    API --> PG
    API --> RD
    API --> MED
    PROM -- "Bearer scrape token" --> MET
    GRAF --> PROM
```

Real-time updates flow over STOMP WebSockets (`/ws`): `/topic/orders/{ref}`, `/topic/stores/{id}/inventory`, `/topic/admin/support`, ruler/live ops topics.

---

## Core Modules & Engineering Highlights

### Catalog, search & storefront
- **Weight-aware catalog search** (`PackSizeQueryParser` + `CatalogQueryService`): queries like `"500 g baby potatoes"`, `"1 l milk"`, `"250g butter"` strip pack-size tokens before matching base product names, return the matching sibling pack-size variant as `preferredVariantSku`, and pre-select that variant on the product card.
- **Variant-group dedup** (`ROW_NUMBER()` over `variant_group_id`) keeps one card per base product; **PgVector** semantic search applies culinary exclusions and a lexical gate ahead of the `+0.08` sponsored boost so sponsored items never outrank a weak match.
- **Expiring-soon clearance markdown** (`V11` `inventory_batches.clearance_discount_pct`, bounded `5–50%` by a DB `CHECK`): Admin sees active batches expiring in the next 24–48 h (strictly never expired batches — `expiry_date < CURRENT_DATE` stays quarantined) and can apply a one-click `%` markdown. Storefront cards show a `CLEARANCE X% OFF` badge and discounted price; checkout pricing is computed server-side using FEFO (earliest-expiring active batch first).
- Catalog metadata and verified product photos are sourced from Open Food Facts (ODbL / DbCL / CC BY-SA 3.0) via `scripts/` export helpers.

### Dark-store inventory & closed-loop replenishment
- **FEFO batches** (`inventory_batches`): reservations and sales pick the earliest non-expired batch; expired batches (`expiry_date < CURRENT_DATE`) are quarantined and excluded from sale (`InventoryBatch` / `InventoryBatchRepository`).
- **Checkout holds**: cart checkout reserves stock for 5 minutes (`status = HELD`), releases on timeout/cancel, and confirms on payment success. Reorder evaluation after a COD sale is deferred through `AfterCommit` so `REQUIRES_NEW` replenishment reads the committed stock.
- **Auto purchase orders**: when `effective available + open PO remaining <= reorderLevel`, `ReplenishmentService` creates a PO (`AUTO_CREATED`), broadcasts `PO_AUTO_CREATED` over STOMP and marks the SKU `PO_GENERATED`. Picker/Admin receive via GRN (`APPROVED → IN_TRANSIT → PARTIALLY_RECEIVED/RECEIVED`), which restocks batches and notifies `restock_subscriptions` ("Notify me") over `/topic/stores/{id}/inventory`.
- **Dev-only auto-fulfill simulator**: `ReplenishmentSimulatorJob` (`FLYCK_AUTO_FULFILL_POS=true`, step `FLYCK_AUTO_FULFILL_POS_STEP_SECONDS=25`) advances open POs to GRN for local demos. It is hard-blocked in `prod` by `DemoModeProdGuard` / `application-prod.yml`.

### Payments, refunds & invoicing
- **Razorpay Test Mode**: `/api/v1/payments/razorpay` order initiation, checkout callback verification, and raw-body HMAC-SHA256 webhook handling (`/api/v1/webhooks/razorpay`) with replay/idempotency protection. Prod profile fails closed if `FLYCK_PAYMENTS_PROVIDER=razorpay` is missing keys (`RazorpayConfig`).
- **3-phase refunds**: `stageRefundForOrder` / `stagePartialRefund` persist a `PaymentRefund` (idempotent key), `dispatchStagedRefund` calls the gateway, and `PaymentReconciliationJob` reconciles stale `PENDING` orders/refunds every 60 s. COD switch and abandon paths are guarded.
- **Legacy `/api/v1/orders/webhook/payment` hardened** (not retired — kept HMAC + 300 s skew in `prod`): the Redis `webhook:idemp:` marker is now written only `AfterCommit` (never before lock/validation, so a transient rollback cannot poison retries for 24 h), and captured `SUCCESS` updates route through `PaymentService.confirmCapturedPayment` so the `PaymentTransaction` moves from `CREATED` to `CAPTURED` instead of being left behind.
- **GST invoice PDF**: `GET /api/v1/orders/{ref}/invoice.pdf` generates a PDF via PDFBox with HSN/tax breakdown, `DEMO GSTIN`, and an explicit "not a filing document" disclaimer (`GstInvoiceService`).

### Auth, security & real-time
- JWT access + refresh tokens, token revocation (`TokenRevocationService`), forgot/reset password (`V9`), explicit CORS allow-list, security headers and strict CSP (`SecurityConfig.buildCspPolicy()`).
- **Redis Lua delivery OTP lock** (`AuthRateLimiter`): 5 wrong OTP guesses lock delivery for 24 h (`429`); a rider or admin can regenerate the OTP (`POST /api/v1/orders/{ref}/delivery-otp/regenerate`, `POST /api/v1/rider/orders/{ref}/regenerate-otp`), which resets the strikes and emails the new code.
- **Nginx CSP parity**: `nginx.conf` mirrors `SecurityConfig.buildCspPolicy()` and appends `${MEDIA_PUBLIC_ORIGIN}` via envsubst so optional `https://` R2/CDN media origins match the backend CSP (Checkout.js, OSM tiles, `/api/`, `/ws/`, OSRM and Razorpay API/telemetry endpoints allowed).
- Separate non-root runtime containers: backend runs as user `flyck` (`eclipse-temurin:21-jre-alpine`), frontend as `nginx` (`nginxinc/nginx-unprivileged:1.27-alpine`).

### AI Support Agent (RAG + tools + guardrails)
- **Policy RAG**: `support_kb_chunks` (seeded by `V10`) is embedded at startup via `SupportPolicyService.backfillEmbeddings()` — idempotently filling `NULL` embeddings with the local 384-dim `EmbeddingService` (11/11 seeded chunks backfilled in dev), then ranked with pgvector `<=>` cosine similarity. If embeddings are unavailable, retrieval falls back to lexical keyword scoring.
- **LLM with deterministic fallback**: `SupportLlmClient` prefers Groq (`GROQ_API_KEY`, `GROQ_MODEL=openai/gpt-oss-20b`) then Gemini; unset keys, `429`s, or errors are classified and the agent runs its deterministic intent planner + tools without crashing startup.
- **Safe tools** (`SupportToolsService`): order status/ETA (scoped to the authenticated customer), restock ETA, refund status, invoice link, ticket list, confirm-gated order cancellation, claim start. Prompt-injection attempts (e.g. "show user 2 orders") are refused with no foreign order data.
- **Photo claims + forensics**: `POST /api/v1/support/tickets` runs EXIF, pHash, C2PA/provenance and 4-way evidence checks, then builds a deterministic `aiSummary` / `aiPriority` / `riskFlag`. Tickets stream live to Admin (`/topic/admin/support`) with the AI summary and CP5-safe partial refund actions.

### Observability
- Spring Boot Actuator + Micrometer Prometheus (`spring-boot-starter-actuator`, `micrometer-registry-prometheus`): `GET /actuator/prometheus` is **ADMIN-only** or accessible with a shared scrape token (`MetricsScrapeAuthFilter`, `X-Metrics-Token` / `Bearer`); `/actuator/**` requires `ROLE_ADMIN`; `/api/v1/health` stays public (`postgres`, `redis`, `demoPaymentsEnabled`).
- **Custom `FlyckMetrics`** (`com.flyck.common.metrics`): gauges for active `HELD` checkout reservations, quarantined expired batches, out-of-stock active SKUs, open PO count & open PO value (INR); counters for payment webhook failures, Razorpay refund failures, AI support escalations; timers for AI support chat and Dish-to-Cart latency.
- **Admin Ops Metrics strip**: `GET /api/v1/admin/ops-metrics` rendered cleanly inside AdminPage → Overview & Ops.
- **Optional monitoring profile**: `docker-compose.monitoring.yml` (`--profile monitoring`) runs Prometheus and Grafana with a pre-provisioned datasource and dashboard (`monitoring/grafana/dashboards/flyck-overview.json`) bound to `127.0.0.1` only.

### Policy & trust pages
- Light/Dark hash routes rendered by `PolicyPage.tsx` / footer `Footer.tsx`: `#/privacy`, `#/terms`, `#/refund`, `#/contact` (Privacy Policy, Terms of Service, Refund & Cancellation, Contact / Grievance) — clearly marked as academic / C-DAC demonstration content with no fabricated legal entity, address or GSTIN.

---

## Repository Layout

```
flyck-backend/          Spring Boot 4.2 API (Java 21, Maven wrapper)
  src/main/java/com/flyck/
    admin/ ai/ auth/ cart/ catalog/ common/ inventory/ notification/
    order/ payment/ picker/ promo/ realtime/ sharedcart/ storage/
    store/ support/ wishlist/
  src/main/resources/db/migration/   Flyway V1 → V12
  src/test/java/com/flyck/           JUnit tests (unit + slice)
  docker-compose.yml                 Dev Postgres (pgvector) + Redis
  docker-compose.prod.yml            Prod override (fail-closed secrets, Nginx)
  docker-compose.monitoring.yml      Optional Prometheus + Grafana
  monitoring/                        Prometheus config template + Grafana provisioning
  .env.example                       Placeholder environment guide
flyck-frontend/         React 19 + TypeScript + Vite 8 + Tailwind 4
  src/pages/            AuthPage, CustomerPage, PickerPage, RiderPage, AdminPage, PolicyPage
  src/components/       catalog/, customer/, admin/, map/, ui/, Footer, SupportModal
  nginx.conf            Templated prod Nginx config (CSP, /api/, /ws/, immutable assets)
  Dockerfile            Multi-stage build → nginx-unprivileged
scripts/                Catalog export / metadata enrichment / media fetch helpers (Python)
e2e-artifacts/          Local audit scripts and screenshots (gitignored)
```

### Database migrations (Flyway, never edited once shipped)
| Version | Purpose |
|---|---|
| V1 | Initial schema |
| V2 | Catalog indexes |
| V3 | Product media & metadata |
| V4 | Operational indexes |
| V5 | Catalog cleanup & normalization |
| V6 | Normalize Amul milk media |
| V7 | Closed-loop replenishment (POs, batches, subscriptions) |
| V8 | Razorpay payments & refunds |
| V9 | Password reset tokens |
| V10 | AI support agent & policy KB (pgvector) |
| V11 | Inventory batch clearance markdown (`clearance_discount_pct` 5–50 check) |
| V12 | Performance indexes (`IF NOT EXISTS`) for hot order/payment/inventory/support queries + HNSW `vector_cosine_ops` index on `product_embeddings` (graceful `EXCEPTION` fallback) |

Flyway runs automatically in `prod` (`ddl-auto: validate`); in local `dev` Flyway is opt-in (`FLYCK_FLYWAY_ENABLED`).

---

## Honest Scope & Caveats

| Area | Status | Notes |
|---|---|---|
| Tax invoice / GST | **Demo** | `GstInvoiceService` prints `DEMO GSTIN` and states the PDF is not a tax filing document. No real GSTIN, company name or address is claimed. |
| Online payments | **Razorpay Test Mode** | No live money movement. COD works locally without keys; `RazorpayConfig` refuses to start in `prod` with `FLYCK_PAYMENTS_PROVIDER=razorpay` and missing keys. |
| Legacy payment webhook | **Hardened, retained** | `/api/v1/orders/webhook/payment` kept for demo/legacy use with HMAC + 300 s skew in `prod`; Redis idempotency written only after commit and captured payments routed through `PaymentService`. |
| AI provider | **Optional** | Works with deterministic fallback when `GROQ_API_KEY`/`GEMINI_API_KEY` are unset; 429/error responses degrade to fallback. |
| `ImageForensicsService.inspectMultimodal4Way` | **Heuristic stub** | Deterministic 4-way evidence-presence summary with a fixed risk penalty — it does not call a vision model even when a Gemini key is present. EXIF, pHash and local C2PA checks are real local checks; the local C2PA marker check is an unverified ASCII heuristic (capped at 0.40, never flags tampering on its own) — Sightengine is optional. |
| Shared-cart synthetic `SPLIT-` paid checkout | **Blocked in prod** | `SharedCartCheckoutGuard` rejects synthetic `SPLIT-` paid checkouts in `prod`/`production` (dev/demo only, never collects money). |
| Transactional email | **Optional SMTP** | Dev uses `DevLogMailSink`; in `prod` without `SMTP_HOST`, `ProdFailClosedMail` logs an error and fails sends closed. The dev sink redacts password-reset tokens by default (`FLYCK_MAIL_DEV_LOG_RAW_BODIES=true` opts in to raw bodies for local debugging). |
| Media storage | **Local dev / optional R2** | Local disk adapter by default; Cloudflare R2 (S3 SDK) when configured. |
| Routing / maps | **OSRM + Leaflet** | Uses public OSRM demo server; falls back to straight-line interpolation if unreachable. OSM tiles rendered via Leaflet. |
| Policy / trust pages | **Academic demo** | C-DAC demonstration text only; no legal entity, address, or binding terms claimed. |
| Auto-fulfill simulator | **Dev only** | `FLYCK_AUTO_FULFILL_POS` hard-blocked in `prod` by `DemoModeProdGuard`. |

---

## Configuration (`.env` placeholders)

Copy `flyck-backend/.env.example` to `flyck-backend/.env` and fill values (never commit real secrets). Key groups:

| Variable | Purpose | Prod required |
|---|---|---|
| `SPRING_PROFILES_ACTIVE` | `dev` or `prod` | `prod` |
| `FLYCK_DEMO` | Seeded demo users/store (blocked in prod) | `false` |
| `FLYCK_CORS_ALLOWED_ORIGINS` | Explicit CORS allow-list | yes |
| `FLYCK_SEED_CATALOG` | Seed demo catalog SKUs + `WELCOME50` coupon on startup (`false` skips to minimal bootstrap/`ADMIN_*` only) | `false` |
| `FLYCK_AUTO_FULFILL_POS`, `FLYCK_AUTO_FULFILL_POS_STEP_SECONDS` | Dev PO auto-fulfill simulator | `false` |
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | PostgreSQL JDBC | yes |
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` | Redis | password yes |
| `JWT_SECRET`, `JWT_EXPIRATION_MS`, `JWT_REFRESH_EXPIRATION_MS` | Token signing (base64 32+ bytes) | yes |
| `PAYMENT_WEBHOOK_SECRET`, `PAYMENT_WEBHOOK_MAX_SKEW_SECONDS` | Legacy webhook HMAC | yes |
| `FLYCK_PAYMENTS_PROVIDER`, `RAZORPAY_KEY_ID`, `RAZORPAY_KEY_SECRET`, `RAZORPAY_WEBHOOK_SECRET`, `RAZORPAY_BASE_URL` | Razorpay Test Mode | yes (if provider=razorpay) |
| `SMTP_HOST`, `SMTP_PORT`, `SMTP_USERNAME`, `SMTP_PASSWORD`, `SMTP_FROM`, `SMTP_STARTTLS`, `FLYCK_MAIL_DEV_LOG_RAW_BODIES` | Transactional email (raw dev log bodies opt-in, default `false`) | recommended |
| `MEDIA_SIGNING_SECRET`, `MEDIA_PUBLIC_BASE_URL`, `MEDIA_PUBLIC_ORIGIN`, `FLYCK_LOCAL_STORAGE_DIR` | Signed media URLs, public base URL & uploads dir | signing secret yes |
| `R2_ENDPOINT`, `R2_ACCESS_KEY`, `R2_SECRET_KEY`, `R2_BUCKET`, `R2_PUBLIC_BASE_URL` | Optional Cloudflare R2 | no |
| `GROQ_API_KEY`, `GROQ_MODEL` (`openai/gpt-oss-20b`), `GEMINI_API_KEY`, `GEMINI_MODEL` | Optional LLM providers | no |
| `SIGHTENGINE_API_USER`, `SIGHTENGINE_API_SECRET` | Optional C2PA/provenance provider | no |
| `OSRM_BASE_URL` | Routing server | no |
| `FLYCK_METRICS_SCRAPE_TOKEN` | Shared token for Prometheus scrape | optional |
| `GRAFANA_ADMIN_USER`, `GRAFANA_ADMIN_PASSWORD` | Monitoring stack only | optional |

Generate a JWT/media secret:

```powershell
$b = New-Object byte[] 32; [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b)
```

---

## Getting Started

### Local development (PowerShell)

Prerequisites: Java 21, Node 22+, Docker Desktop.

```powershell
# 1. Start Postgres (pgvector:16) + Redis (7)
cd flyck-backend
docker compose up -d postgres redis

# 2. Configure backend
Copy-Item .env.example .env
# edit .env: set DB_PASSWORD to match compose (default flyck_password), JWT_SECRET, MEDIA_SIGNING_SECRET

# 3. Run backend (dev profile, port 8080)
.\mvnw.cmd spring-boot:run

# 4. Run frontend (port 5173) in a second terminal
cd ..\flyck-frontend
npm install
npm run dev
```

Open `http://localhost:5173`. Backend health: `http://localhost:8080/api/v1/health`.

In dev (`FLYCK_DEMO=true`, `FLYCK_DEMO_PASSWORD` unset → `Password@123`), seeded accounts are:
`akshat@flyck.dev` (customer), `picker1@flyck.dev`, `rider1@flyck.dev`, `admin@flyck.dev` (password `Password@123`). Demo accounts are never seeded in `prod`.

Optional local extras: set `FLYCK_AUTO_FULFILL_POS=true` to let the simulator advance POs to GRN automatically; leave Razorpay keys blank to use COD and the dev demo-payment path.

### Production-style stack with Docker

```powershell
cd flyck-backend
# .env must define all required prod secrets (DB_PASSWORD, REDIS_PASSWORD, JWT_SECRET,
# PAYMENT_WEBHOOK_SECRET, MEDIA_SIGNING_SECRET, FLYCK_CORS_ALLOWED_ORIGINS, RAZORPAY_* if provider=razorpay)
docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d --build
```

- Frontend: `http://localhost:80` (Nginx → backend `/api/` + `/ws/`).
- Postgres/Redis are not exposed to the host.
- Flyway migrates `V1 → V12` automatically; Hibernate validates the schema.

### Optional monitoring stack (Prometheus + Grafana)

```powershell
cd flyck-backend
docker compose -f docker-compose.yml -f docker-compose.prod.yml -f docker-compose.monitoring.yml `
  --profile monitoring up -d
```

Set `FLYCK_METRICS_SCRAPE_TOKEN` (shared with the backend) and `GRAFANA_ADMIN_USER` / `GRAFANA_ADMIN_PASSWORD`. Prometheus: `http://127.0.0.1:9090`; Grafana: `http://127.0.0.1:3001` (dashboard "Flyck Overview" pre-provisioned). Both bind to `127.0.0.1` only — never expose `/actuator/**` publicly.

---

## Tests & Verification

Run backend tests and build:

```powershell
cd flyck-backend
.\mvnw.cmd test package
```

Run frontend type-check, build and scan `dist/` for leaked secrets/localhost URLs:

```powershell
cd flyck-frontend
npx tsc --noEmit
npm run build
```

GitHub Actions CI ([`.github/workflows/ci.yml`](.github/workflows/ci.yml)) runs the backend tests against hermetic `pgvector/pgvector:pg16` + `redis:7-alpine` service containers (`FLYCK_FLYWAY_ENABLED=true`, `FLYCK_SEED_CATALOG=false`) and the frontend type-check, build, and `dist/` leak scan on every push to `main` and pull request.

### v1.1.0 (P1 integrity, performance & CI) notes

- **`V12__perf_indexes.sql`**: additive, idempotent indexes for hot lookups (`orders`, `order_items`, `payment_transactions`, `payment_refunds`, `inventory_ledger`, `store_inventory`, `support_tickets`) plus an HNSW `vector_cosine_ops` index on `product_embeddings` with a graceful fallback if pgvector lacks HNSW support.
- **Integrity**: GRN rejects over-receipt and duplicate batch codes (`409`); admin PO receive no longer clamps `Math.max(1, remaining)`; `verifyItemBatch` requires matching real batch records; stranded packed-order recovery isolates each order in its own `REQUIRES_NEW` transaction; expired reservation/batch sweeps are batched.
- **Checkout & shared cart**: price quotes are consumed atomically (`GETDEL`, restored on rollback), checkout `Idempotency-Key` is claimed with `SET NX PX` and reused across retries of unchanged cart state; shared-cart `/pay-share` is disabled with an honest message when demo payments are off; commit lock fails closed on Redis errors.
- **Post-commit consistency**: STOMP broadcasts and `stock:{store}:{sku}` cache writes are deferred via `AfterCommit`; stock cache entries carry a 10-minute TTL.
- **Security & transport**: rider delivery OTP/photo key moved from query params to a validated JSON body; SSRF guard blocks IPv6 `fe80::/10` and caps response headers; STOMP rider pings require `RIDER` role, assigned order, and are throttled per rider (1 / 2 s); `DataSeeder` gates demo catalog + `WELCOME50` behind `FLYCK_SEED_CATALOG`; `DevLogMailSink` redacts password-reset tokens by default; local C2PA ASCII heuristic cannot flag provenance on its own.
- **Dependencies**: removed unused `onnxruntime` and redundant explicit `spring-security-web`; `*.sh` files pinned to LF via `.gitattributes`.

### Verified release results (CP7 gate)

| Gate | Result |
|---|---|
| Backend ``.\mvnw.cmd test package`` | **143 tests, 0 failures, 0 errors, 0 skipped** (31 test classes) — BUILD SUCCESS (v1.1.0 P1 gate) |
| Frontend `npx tsc --noEmit` | exit 0 |
| Frontend `npm run build` | exit 0 (`dist/` built) |
| `dist/` secret/localhost leak scan | 0 hits across 16 patterns |
| Live browser audit (dev, headless Chrome/CDP) | **19/19 checks passed**, 0 console errors, 0 page errors, 0 unexpected 4xx/5xx |
| Responsive Light/Dark matrix | 8/8 passed (`375×812`, `390×844`, `768×1024`, `1440×900`; Light `#F2F4F1`, Dark `#1C1D20`; no horizontal overflow) |
| Fresh empty-DB `prod` boot | Flyway validated 12 migrations, applied `V1 → V12`, second boot re-validated + `ddl-auto: validate`, `/api/v1/health` → `postgres: UP, redis: UP, demoPaymentsEnabled: false` |
| `DemoModeProdGuard` | refuses to start `prod` with `FLYCK_AUTO_FULFILL_POS=true` (`IllegalStateException`) |
| Docker images | `flyck-backend:latest` runs as `uid=100(flyck)`; `flyck-frontend:latest` runs as `uid=101(nginx)`; Nginx CSP verified (Checkout.js, OSM tiles, `MEDIA_PUBLIC_ORIGIN` substitution, `/api/`, `/ws/`) |
| Live audit caveats | Headless Chrome did not persist the browser download file; the invoice was verified via `GET /api/v1/orders/{ref}/invoice.pdf` → `200 application/pdf` (`%PDF-`). Razorpay/Groq/SMTP paths were exercised via unit tests and deterministic fallback (keys unset in local dev). |

Focused CP7 test classes (all passing): `LegacyWebhookHardeningTest` (3), `ClearanceMarkdownTest` (5), `PackSizeQueryParserTest` (4), `FlyckMetricsTest` (2), `MetricsScrapeAuthFilterTest` (2), `SupportPolicyEmbeddingBackfillTest` (3), `OrderOtpRegenerationControllerTest` (3), `InventoryReorderAfterCommitTest` (3), `SupportPhotoClaimTriageTest` (3).

P1 (`v1.1.0`) regression classes added: `P1InventoryAdminIntegrityTest` (5), `P1QuoteConsumptionTest` (3), `OrderP1IntegrityTest` (6), `SsrfLinkLocalP1Test` (3), `LiveOpsStompPingGuardTest` (4), `PaymentWebhookLockLiveTest` (2 live PostgreSQL nested-`REQUIRES_NEW` checks), plus added cases in `SharedCartCheckoutGuardTest` and `FlyckMailServiceTest`.
