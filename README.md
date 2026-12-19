# LedgerIQ

A private, single-owner personal finance app: envelope budgeting, paychecks, credit, student loans, net worth and cash-flow forecasting. Dark, minimal, works on desktop and as an iPhone home-screen app.

**Deploying:** see [DEPLOY.md](DEPLOY.md).

## What it does

- **Envelope budget.** Each paycheck account is a *main envelope* with its own "Ready to Assign". You give every dollar a job; unspent money rolls over. "Same as last time" and "Fill targets" make it a 30-second routine.
- **Paychecks.** Deposits that land in two accounts on the same day count as one paycheck.
- **Credit cards.** A card purchase moves money from the spending envelope into that card's payment envelope, so the bill is always covered. All cards count toward total credit line and utilization; idle cards are flagged.
- **Student loans.** Federal loans tracked from the servicer's numbers: daily interest (matching the servicer's rounding), payments split per loan group with interest first, a payoff projection and an extra-payment slider.
- **Accounts Plaid can't reach** (Apple Savings, Apple Card). Transfers seen in your linked accounts show up as *estimated* entries; the monthly Wallet CSV import confirms them and skips duplicates. An iOS Shortcut can send the export in one tap.
- **Forecast.** Day-by-day projection of checking from detected paychecks, recurring bills, card due dates and loan payments, with a floor alert.
- **Goals.** Split Apple Savings into goals with targets and dates; see the monthly amount needed and whether you're on pace. Goals can't claim more than the account holds.
- **Reports.** Income vs. spending by month, spending by envelope vs. your average, top merchants, savings rate.
- **Two-factor sign-in.** Authenticator-app codes (RFC 6238) with one-time recovery codes; codes can't be replayed.
- **Net worth, recurring charges, alerts, auto-sort rules.**

## Stack

| | |
|---|---|
| Backend | Java 21, Spring Boot 3.5, Spring JDBC, Flyway, PostgreSQL |
| Web | React 18, TypeScript, Vite, Tailwind CSS 4, TanStack Query, Recharts |
| Bank data | Plaid (`/transactions/sync`, webhooks, update-mode re-auth) |
| Hosting | Render (API + Postgres), Vercel (web) |

```
backend/   Spring Boot API     src/main/resources/db/migration holds the schema
web/       React app
render.yaml, DEPLOY.md
```

## Design decisions

- **Money** is `NUMERIC(19,4)` / `BigDecimal` everywhere. **Negative = money leaving the account**; Plaid's sign is flipped at ingestion.
- **Envelope balances are never stored**: they are the sum of a ledger (`envelope_entry`). Ready to Assign = account balance − envelope balances.
- **Nothing financial is hard-deleted.** Envelopes and main envelopes are archived.
- **Security:** one owner account (sign-up closes after the first), PBKDF2 password hashing, short-lived HS256 tokens, Plaid access tokens encrypted with AES-256-GCM, personal API tokens stored as SHA-256 hashes and only accepted on the import endpoint. The Plaid webhook carries no data we trust; it only triggers a sync.

## Tests

- `backend/src/test`: unit tests for TOTP (RFC 6238 test vectors), goal math, loan math (checked against CRI's own figures), CSV parsing, forecasting and recurring detection, mirroring/reconciliation, crypto and config.
- The services were also exercised end to end against PostgreSQL 16 (setup, envelopes, card shifts, loan payments and reversal, mirroring and CSV reconciliation, paycheck grouping, forecast, alerts).
- CI (`.github/workflows/ci.yml`) builds and tests the backend and builds the web app on every push.

## Not built yet

- Native iOS app (planned: Expo / React Native on the same API)
- Plaid Liabilities/Investments products (card APR/due dates are entered by hand; Trial plan may not include them)
- Receipts, tax tagging, debt payoff planner for credit cards
