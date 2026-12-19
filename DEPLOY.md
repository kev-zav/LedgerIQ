# Deploying LedgerIQ

About 20–30 minutes. You need accounts at **GitHub**, **Plaid**, **Render** (backend + database) and **Vercel** (web app).
Do everything in **Sandbox** first (fake bank data), then switch to real accounts at the end.

---

## 1. Put the code on GitHub

Push this folder to your `LedgerIQ` repository (a new branch is fine, e.g. `v2`). Keep the repo **private**: it's your finance app.

## 2. Make two secret keys

On your computer:

```bash
openssl rand -base64 32   # → JWT_SECRET
openssl rand -base64 32   # → TOKEN_ENCRYPTION_KEY
```

Save both somewhere safe (a password manager). `TOKEN_ENCRYPTION_KEY` encrypts your Plaid bank tokens. **If you lose it, every bank must be re-linked**, which uses up Plaid Items. Never change it once you're live.

## 3. Plaid keys (Sandbox)

1. https://dashboard.plaid.com → **Developers → Keys**.
2. Copy your **client_id** and **Sandbox secret**.

## 4. Backend + database on Render

1. Render → **New → Blueprint** → choose the repo/branch. It reads `render.yaml` and creates `ledgeriq-api` and `ledgeriq-db`.
2. Fill in the variables it asks for:

| Variable | Value |
|---|---|
| `JWT_SECRET` | first key from step 2 |
| `TOKEN_ENCRYPTION_KEY` | second key from step 2 |
| `PLAID_CLIENT_ID` | from step 3 |
| `PLAID_SECRET` | Sandbox secret from step 3 |
| `CORS_ORIGINS` | `http://localhost:5173` for now (you'll change it in step 6) |
| `PLAID_WEBHOOK_URL` | `https://ledgeriq-api.onrender.com/api/plaid/webhook` (use your service's real URL) |
| `PLAID_REDIRECT_URI` | leave empty for now |

3. Deploy. The first build takes a few minutes (it also runs the unit tests).
4. Open `https://<your-api>.onrender.com/api/health`; it should say `{"status":"ok"}`.

> **Plans:** `render.yaml` uses Render's smallest *paid* web service and database. The free web plan sleeps when idle, which means missed Plaid webhooks and skipped nightly jobs (interest, net-worth snapshots, alerts). Check current prices at render.com/pricing. Turn on database backups if your plan offers them.

## 5. Web app on Vercel

1. Vercel → **Add New → Project** → import the repo.
2. **Root Directory:** `web`. Framework: **Vite** (auto-detected).
3. Environment variable: `VITE_API_URL` = `https://<your-api>.onrender.com` (no trailing slash).
4. Deploy and note the URL, e.g. `https://ledgeriq.vercel.app`.

## 6. Connect the two

On Render (`ledgeriq-api` → Environment):
- `CORS_ORIGINS` = your Vercel URL (e.g. `https://ledgeriq.vercel.app`)
- `PLAID_REDIRECT_URI` = your Vercel URL + `/oauth` (e.g. `https://ledgeriq.vercel.app/oauth`)

In the Plaid Dashboard → **Developers → API → Allowed redirect URIs**, add that same `/oauth` URL.
(Chase, Capital One and Citi use OAuth, so this is required for them.)

Save; Render redeploys.

## 7. First sign-in

Open your Vercel URL. The first visit asks you to **create the owner account**. After that, sign-up is closed for good; only you can sign in.

Then turn on **Settings → Two-factor sign-in** and save the recovery codes in your password manager.

## 8. Try it with Sandbox data

Accounts → **Connect a bank** → pick any bank → username `user_good`, password `pass_good`.
You'll get fake accounts and transactions to play with: envelopes, assigning, rules, forecast.

---

## 9. Going live with your real accounts

1. In the Plaid Dashboard, apply for the **Trial plan** (free, real data, **10 Items for life**; removing one does *not* give the slot back). Then set your Link **use case** under *Customize → Link* if the dashboard asks.
2. **Start from a clean database** so Sandbox data doesn't mix with real data: in Render, delete `ledgeriq-db`, then re-sync the Blueprint to recreate it.
3. On Render set `PLAID_ENV=production` and `PLAID_SECRET` = your **Production** secret.
4. Open the app, create your owner account again, then connect **each bank once**:

| # | Login | Brings in |
|---|---|---|
| 1 | Wintrust | checking |
| 2 | Capital One | 360 checking + Quicksilver |
| 3 | Chase | Sapphire, Freedoms, Amazon card |
| 4 | Citi | both cards |
| 5 | Empower | 401(k) |
| 6 | Fidelity | Roth IRA |

If a connection breaks later, use **Reconnect** on the Accounts page. It repairs the same Item and doesn't use a new slot.

## 10. Set up your money (once)

1. **Envelopes → Add main envelope:** Wintrust, then Capital One (rename it "Discover" if you like).
2. **Envelopes → New envelope** in Wintrust: your bills and spending, a *Card payment* envelope for each card you use (Sapphire, Citi), a *Loan payment* envelope "Student loans" with a monthly target of $190.46, and an *Outbound* "To Apple Savings".
3. **Settings → Payroll text:** a word or two from your paycheck deposit (e.g. your employer's name) so both deposits count as one paycheck.
4. **Student loans → Add loan group** four times (AA, AB, AC, AD) with the numbers from CRI's site. Use the *effective* rate.
5. **Accounts → Add manual account:** Apple Savings, your current balance, today's date, "Copy transfers that mention" = `apple savings` (match whatever Wintrust shows on those transfers), import checked. Add **Apple Card** as a manual credit card with its limit, so it counts in your total credit line.
6. **Settings → Auto-sort rules** for merchants you see often.
7. **Goals:** split Apple Savings into what it's for (emergency fund, car, trips).

## 11. iPhone

- **Home screen app:** open your Vercel URL in Safari → Share → **Add to Home Screen**. It opens full-screen like an app.
- **Wallet exports in one tap:** Settings → *iPhone Shortcut* has the steps and your import URL. The token is shown once; store it in the Shortcut only.

---

## Running it locally (optional)

```bash
# database
docker run -d --name ledgeriq-pg -e POSTGRES_PASSWORD=postgres -e POSTGRES_DB=ledgeriq -p 5432:5432 postgres:16

# backend (needs JWT_SECRET, TOKEN_ENCRYPTION_KEY and Plaid sandbox keys in your environment)
cd backend && mvn spring-boot:run

# web
cd web && cp .env.example .env && npm install && npm run dev   # http://localhost:5173
```
