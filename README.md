# AI Bank Statement Analyzer

A full-stack personal finance dashboard that parses bank statement PDFs (including password-protected statements), extracts and categorizes transactions using a local LLM, stores records in Oracle Database, visualizes spending analytics and trends, and provides an AI financial assistant — all running privately on your own machine.

![Java](https://img.shields.io/badge/Java-21-007396?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.0.2-6DB33F?logo=springboot&logoColor=white)
![Angular](https://img.shields.io/badge/Angular-20-DD0031?logo=angular&logoColor=white)
![Oracle](https://img.shields.io/badge/Oracle%20DB-XE%2021c-F80000?logo=oracle&logoColor=white)
![Chart.js](https://img.shields.io/badge/Chart.js-4.5-FF6384?logo=chartdotjs&logoColor=white)
![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)

> **Privacy First:** Financial statements are processed locally using an OpenAI-compatible local LLM server (such as LM Studio) — your bank data never leaves your machine.

---

## Features

- **Layout-Preserving PDF Extraction:** Uses Apache PDFBox with a custom `LayoutTextStripper` to keep Deposit, Withdrawal, and Balance columns aligned with compact pipe-separated rows for fewer LLM tokens and higher extraction accuracy.
- **Password-Protected PDF Unlocker:** Decrypts locked bank statement PDFs and downloads an unlocked copy directly from the UI.
- **AI Transaction Parsing & Balance Verification:** Streams structured JSON responses from a local LLM (`json_schema` strict mode) page-by-page, then deterministically cross-checks consecutive running balances to auto-correct Debit/Credit misclassifications (supports both ascending and descending statements).
- **Transaction Management:** Inline editing, sorting, manual entry, batch save with database ID synchronization, single-row deletion, and bulk month clearing.
- **Spending Analytics & Trends:** Interactive Chart.js dashboards with Pie/Bar toggles, ranked expense category breakdowns, KPI cards (Inflow, Outflow, Net Savings, Savings Rate), and multi-month category trend comparisons.
- **AI Financial Assistant:** Ask natural-language questions about any date range. Totals, counts, and category breakdowns are pre-computed deterministically in Java before calling the LLM to avoid arithmetic hallucinations.
- **Environment-Safe Profiles:** Spring profiles (`local` / `prod`) with git-ignored `.env` loading so secrets are never committed or packaged inside the JAR.

---

## Architecture

```mermaid
flowchart LR
    UI["Angular 20 Dashboard\n(Chart.js / ng2-charts)"] -->|REST API| API["Spring Boot 4 Backend\n(StatementController)"]
    API --> PDF["PdfExtractorService\n(Apache PDFBox)"]
    API --> LLM["LlmService\n(SSE + JSON Schema)"]
    API --> DB[("Oracle Database XE\n(Spring Data JPA)")]
    LLM -->|OpenAI-compatible API| LocalAI["Local LLM Server\n(e.g., LM Studio)"]
```

---

## Tech Stack

| Layer | Technologies |
| :--- | :--- |
| **Backend** | Java 21, Spring Boot 4.0.2, Spring Web MVC, Spring Data JPA, Apache PDFBox, Jackson (`jsr310`), Lombok |
| **Frontend** | Angular 20, TypeScript 5.9, Chart.js 4.5, `ng2-charts` 10 |
| **Database** | Oracle Database (tested with Oracle XE 21c, `ojdbc11`) |
| **AI / LLM** | Any OpenAI-compatible local server (e.g., LM Studio) with streaming SSE and structured `json_schema` support |
| **Build Tooling** | Maven (`mvnw`), Angular CLI (`npm`) |

---

## Screenshots

> *Add screenshots or a short demo GIF of each tab inside `docs/screenshots/` and update the links below.*

| Records & PDF Upload | Summary Analytics | Category Trends | AI Assistant |
| :---: | :---: | :---: | :---: |
| *Screenshot coming soon* | *Screenshot coming soon* | *Screenshot coming soon* | *Screenshot coming soon* |

---

## Project Structure

```text
.
├── .env.example                 # Safe template for local environment variables
├── docs/
│   └── schema.sql               # Reference Oracle DDL for BANK_TRANSACTIONS
├── pom.xml                      # Spring Boot Maven configuration
└── src/
    ├── main/
    │   ├── java/com/example/bankstatementai/
    │   │   ├── DemoApplication.java
    │   │   ├── config/          # CORS (WebConfig) & JacksonConfig
    │   │   ├── controller/      # StatementController (REST API)
    │   │   ├── dao/             # TransactionRepository (Spring Data JPA)
    │   │   ├── model/           # BankTransaction entity
    │   │   └── service/         # PdfExtractorService & LlmService
    │   ├── resources/
    │   │   ├── application.yaml       # Shared config (no secrets)
    │   │   ├── application-prod.yaml  # Production profile overrides
    │   │   └── application-local.yaml # Local dev overrides (git-ignored)
    │   └── ui/                  # Angular 20 frontend application
    └── test/
        └── java/com/example/bankstatementai/
            └── DemoApplicationTests.java
```

---

## Getting Started

### Prerequisites

- **Java 21+** and **Maven** (or the included `./mvnw` / `mvnw.cmd`)
- **Node.js 20+** and **npm**
- **Oracle Database** (e.g., Oracle Database XE 21c running on `localhost:1521/xe`)
- **Local LLM Server** exposing an OpenAI-compatible API (e.g., [LM Studio](https://lmstudio.ai/) on `http://localhost:1235/v1`)

### 1. Configure environment variables

Copy `.env.example` to `.env` in the project root and update it with your local Oracle credentials and LLM model ID:

```bash
cp .env.example .env
```

On Windows PowerShell:

```powershell
Copy-Item .env.example .env
```

Key variables:

| Variable | Description | Example |
| :--- | :--- | :--- |
| `SPRING_PROFILES_ACTIVE` | Active Spring profile (`local` or `prod`) | `local` |
| `DB_HOST` / `DB_PORT` / `DB_NAME` | Oracle connection details | `localhost` / `1521` / `xe` |
| `DB_USERNAME` / `DB_PASSWORD` | Oracle database credentials | `system` / `your_password` |
| `SERVER_PORT` | Spring Boot HTTP port | `8080` |
| `LLM_BASE_URL` | OpenAI-compatible base URL | `http://localhost:1235/v1` |
| `LLM_MODEL` | Model ID loaded in your LLM server | `qwen3.5-9b` |
| `LLM_ENABLE_THINKING` | Enable/disable reasoning tokens | `false` |
| `LLM_LOG_STREAM` | Print live token stream to backend logs | `true` |
| `LLM_TIMEOUT_SECONDS` | Request timeout per page/query | `300` |

> `.env` and `application-local.yaml` are git-ignored. Never commit real credentials or personal bank statement PDFs (`*.pdf` and `*.csv` are ignored as well).

### 2. Run the backend (Spring Boot)

```bash
./mvnw spring-boot:run
```

On Windows PowerShell:

```powershell
.\mvnw.cmd spring-boot:run
```

The API starts on `http://localhost:8080`. With the default `local` profile, Hibernate (`ddl-auto: update`) creates the `BANK_TRANSACTIONS` table automatically. A reference DDL script is also available in [`docs/schema.sql`](docs/schema.sql).

### 3. Run the frontend (Angular)

```bash
cd src/main/ui
npm install
npm start
```

Open `http://localhost:4200` in your browser.

---

## REST API Endpoints

Base path: `/api/statement`

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `POST` | `/upload` | Multipart upload (`file`, `bankName`); extracts PDF text and returns AI-categorized transactions |
| `POST` | `/unlock` | Multipart upload (`file`, `password`); returns an unlocked PDF download |
| `POST` | `/save-all` | Saves or updates a list of `BankTransaction` records in Oracle |
| `GET` | `/fetch?startDate=YYYY-MM-DD&endDate=YYYY-MM-DD` | Fetches transactions in a date range (newest first) |
| `GET` | `/category-trend?category=...&startDate=...&endDate=...` | Fetches transactions for a category across a date range |
| `DELETE` | `/delete-range?startDate=YYYY-MM-DD&endDate=YYYY-MM-DD` | Deletes all transactions within a date range |
| `DELETE` | `/{id}` | Deletes a single transaction by ID |
| `POST` | `/ai-chat?startDate=YYYY-MM-DD&endDate=YYYY-MM-DD` | Sends pre-computed totals + transactions + prompt body to the local LLM |

---

## Spring Profiles

- **`local` (default):** Activates automatically when no profile is specified (`spring.profiles.default: local`). Loads `.env` from the project root via `spring.config.import: optional:file:.env[.properties]`.
- **`prod`:** Activate with `SPRING_PROFILES_ACTIVE=prod` or `--spring.profiles.active=prod`. Uses `ddl-auto: validate`, disables SQL logging and LLM stream logs, hides stack traces from error responses, and reads all credentials from host environment variables.

---

## Planned Improvements

- [ ] Move the hardcoded API base URL (`http://localhost:8080`) in Angular into environment config files
- [ ] Add multi-bank presets and duplicate transaction detection on import
- [ ] Add unit tests for `PdfExtractorService` and balance-verification logic using anonymized mock statements
- [ ] Add Docker Compose setup for one-command startup

---

## License

This project is licensed under the [MIT License](LICENSE).
