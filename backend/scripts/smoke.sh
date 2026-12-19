#!/usr/bin/env bash
# Smoke test against a running LedgerIQ API (fresh database).
# Usage: API=http://localhost:8080 ./scripts/smoke.sh
set -euo pipefail
API=${API:-http://localhost:8080}
PASS=0
TODAY=$(date +%F)

fail() { echo "  FAIL $1"; echo "       $2"; exit 1; }
ok() { echo "  ok   $1"; PASS=$((PASS + 1)); }
# call METHOD PATH [JSON] -> body on stdout, status in $STATUS
call() {
  local method=$1 path=$2 data=${3:-}
  local args=(-s -o /tmp/body -w '%{http_code}' -X "$method" "$API$path" -H "Authorization: Bearer ${TOKEN:-}")
  [[ -n $data ]] && args+=(-H 'Content-Type: application/json' -d "$data")
  STATUS=$(curl "${args[@]}")
  cat /tmp/body
}
expect() { # expect "name" "jq-boolean-expr" json
  if echo "$3" | jq -e "$2" >/dev/null 2>&1; then ok "$1"; else fail "$1" "$(echo "$3" | head -c 600)"; fi
}
totp() { python3 - "$1" <<'PY'
import base64, hmac, hashlib, struct, sys, time
key = base64.b32decode(sys.argv[1] + "=" * (-len(sys.argv[1]) % 8))
h = hmac.new(key, struct.pack(">Q", int(time.time()) // 30), hashlib.sha1).digest()
o = h[-1] & 15
print("%06d" % ((struct.unpack(">I", h[o:o + 4])[0] & 0x7fffffff) % 1000000))
PY
}

echo "auth"
expect "health" '.status == "ok"' "$(call GET /api/health)"
expect "setup required on a fresh database" '.setupRequired == true' "$(call GET /api/auth/status)"
R=$(call POST /api/auth/setup '{"email":"owner@example.com","password":"correct horse battery staple"}')
TOKEN=$(echo "$R" | jq -r .token); expect "setup returns a token" '.token | length > 20' "$R"
SAVED=$TOKEN; TOKEN=
call GET /api/accounts >/dev/null; [[ $STATUS == 401 ]] && ok "API refuses requests without a token" || fail "no-token request" "status $STATUS"
call POST /api/auth/setup '{"email":"x@example.com","password":"another long password"}' >/dev/null
[[ $STATUS == 403 ]] && ok "second owner refused" || fail "second owner" "status $STATUS"
TOKEN=$SAVED

echo "accounts and budget"
R=$(call POST /api/accounts/manual "{\"name\":\"Checking\",\"type\":\"DEPOSITORY\",\"openingBalance\":1000,\"openingDate\":\"2026-01-01\"}")
CHK=$(echo "$R" | jq .id); expect "manual checking account" '.currentBalance == 1000' "$R"
R=$(call POST /api/budget/mains "{\"accountId\":$CHK,\"name\":\"Checking\"}")
MAIN=$(echo "$R" | jq '.mains[0].id'); expect "main envelope, RTA = balance" '.mains[0].readyToAssign == 1000' "$R"
R=$(call POST /api/budget/envelopes "{\"mainEnvelopeId\":$MAIN,\"name\":\"Groceries\",\"type\":\"SPENDING\",\"targetType\":\"MONTHLY\",\"targetAmount\":400}")
GRO=$(echo "$R" | jq '.mains[0].envelopes[0].id'); expect "envelope created with a need of 400" '.mains[0].envelopes[0].needed == 400' "$R"
call POST /api/budget/envelopes "{\"mainEnvelopeId\":$MAIN,\"name\":\"Student loans\",\"type\":\"LOAN_PAYMENT\",\"targetType\":\"MONTHLY\",\"targetAmount\":190.46}" >/dev/null
R=$(call POST /api/budget/assign "{\"mainEnvelopeId\":$MAIN,\"items\":[{\"envelopeId\":$GRO,\"amount\":300}]}")
expect "assigning 300 leaves 700" '.mains[0].readyToAssign == 700' "$R"
call POST /api/budget/assign "{\"mainEnvelopeId\":$MAIN,\"items\":[{\"envelopeId\":$GRO,\"amount\":5000}]}" >/dev/null
[[ $STATUS == 400 ]] && ok "over-assigning refused with 400" || fail "over-assign" "status $STATUS"
R=$(call POST /api/transactions "{\"accountId\":$CHK,\"date\":\"$TODAY\",\"amount\":-50,\"description\":\"TRADER JOES\"}")
TX=$(echo "$R" | jq .id)
call PUT "/api/transactions/$TX/allocations" "{\"allocations\":[{\"envelopeId\":$GRO,\"amount\":-50}]}" >/dev/null
R=$(call GET /api/budget)
expect "spending moves the envelope, not Ready to Assign" '.mains[0].readyToAssign == 700 and .mains[0].envelopes[0].balance == 250' "$R"
expect "transactions list with ISO dates and allocation" ".[0].date == \"$TODAY\" and .[0].allocations[0].envelopeName == \"Groceries\"" "$(call GET "/api/transactions?from=2026-01-01")"
expect "last assignment remembered" 'length == 1 and .[0].amount == 300' "$(call GET "/api/budget/last-assignment?mainEnvelopeId=$MAIN")"

echo "student loans"
R=$(call POST /api/loans/bulk '[
 {"servicer":"CRI","groupCode":"AA","loanType":"DIRECT SUB","regulatoryRate":5.5,"effectiveRate":4.5,"principal":3625,"unpaidInterest":17.85,"monthlyPayment":50,"dueDay":26,"asOf":"2026-12-18"},
 {"servicer":"CRI","groupCode":"AB","loanType":"DIRECT SUB","regulatoryRate":6.53,"effectiveRate":5.53,"principal":5500,"unpaidInterest":33.30,"monthlyPayment":62.54,"dueDay":26,"asOf":"2026-12-18"},
 {"servicer":"CRI","groupCode":"AC","loanType":"DIRECT UNSUB","regulatoryRate":6.53,"effectiveRate":5.53,"principal":2000,"unpaidInterest":243.96,"monthlyPayment":27.92,"dueDay":26,"asOf":"2026-12-18"},
 {"servicer":"CRI","groupCode":"AD","loanType":"DIRECT SUB","regulatoryRate":6.39,"effectiveRate":5.39,"principal":5500,"unpaidInterest":32.46,"monthlyPayment":50,"dueDay":26,"asOf":"2026-12-18"}]')
expect "4 loans, 190.46/month, 2.39/day" '(.loans | length) == 4 and .monthlyPayment == 190.46 and .dailyInterest == 2.39' "$R"
expect "balance includes interest accrued since 12/18" '.totalBalance > 16952.57' "$R"
expect "payoff projection" '.months > 60 and (.balanceByMonth | last) == 0' "$(call GET '/api/loans/projection?extra=100')"

echo "Apple Savings import"
R=$(call POST /api/accounts/manual '{"name":"Apple Savings","type":"DEPOSITORY","openingBalance":6900,"openingDate":"2026-12-18","mirrorPattern":"apple savings","fileImport":true}')
APL=$(echo "$R" | jq .id)
printf 'Transaction Date,Description,Type,Amount\n12/20/2026,Transfer from Wintrust,Deposit,500.00\n12/31/2026,Interest Paid,Interest,21.37\n' > /tmp/apple.csv
R=$(curl -s -X POST "$API/api/import/$APL" -H "Authorization: Bearer $TOKEN" -F "file=@/tmp/apple.csv;type=text/csv")
expect "multipart CSV import" '.added == 2' "$R"
R=$(call POST /api/tokens '{"name":"Shortcut"}'); APITOKEN=$(echo "$R" | jq -r .token)
expect "API token issued" '.token | startswith("liq_")' "$R"
R=$(curl -s -X POST "$API/api/import/$APL" -H "Authorization: Bearer $APITOKEN" -H 'Content-Type: text/csv' --data-binary @/tmp/apple.csv)
expect "raw-body import with API token: duplicates skipped" '.added == 0 and .duplicates == 2' "$R"
STATUS=$(curl -s -o /dev/null -w '%{http_code}' "$API/api/accounts" -H "Authorization: Bearer $APITOKEN")
[[ $STATUS == 401 ]] && ok "API token can't read other endpoints" || fail "api token scope" "status $STATUS"
expect "Apple Savings balance 6900 + 521.37" ".[] | select(.id == $APL) | .currentBalance == 7421.37" "$(call GET /api/accounts)"

echo "goals, planning, reports"
R=$(call POST /api/goals "{\"name\":\"Emergency fund\",\"targetAmount\":10000,\"targetDate\":\"2027-12-01\",\"accountId\":$APL}")
GOAL=$(echo "$R" | jq '.goals[0].id')
expect "goal allocation" '.goals[0].allocated == 6000 and .goals[0].percent == 60' "$(call POST "/api/goals/$GOAL/allocate" '{"amount":6000}')"
call POST "/api/goals/$GOAL/allocate" '{"amount":99999}' >/dev/null
[[ $STATUS == 400 ]] && ok "can't set aside more than the account holds" || fail "goal over-allocate" "status $STATUS"
expect "dashboard" '.netWorth != null and (.mains | length) == 1 and .loans.monthlyPayment == 190.46' "$(call GET /api/dashboard)"
expect "forecast includes the loan payment" '[.events[] | select(.label == "Student loans")] | length >= 1' "$(call GET '/api/forecast?days=60')"
expect "reports" '(.months | length) == 6' "$(call GET /api/reports)"
expect "settings saved" '.forecast_floor == "50"' "$(call PUT /api/settings '{"forecast_floor":"50","payroll_pattern":"acme payroll"}')"
expect "rule created" 'length == 1' "$(call POST /api/rules "{\"pattern\":\"trader joe\",\"envelopeId\":$GRO}")"
expect "recurring detection runs" '.created >= 0' "$(call POST /api/recurring/detect)"
expect "alerts list" 'type == "array"' "$(call GET /api/alerts)"

echo "two-factor"
R=$(call POST /api/auth/2fa/setup); SECRET=$(echo "$R" | jq -r .secret)
expect "2FA setup returns an otpauth link" '.otpauthUri | startswith("otpauth://totp/")' "$R"
R=$(call POST /api/auth/2fa/enable "{\"code\":\"$(totp "$SECRET")\"}")
expect "2FA enabled with 10 recovery codes" '.recoveryCodes | length == 10' "$R"
RECOVERY=$(echo "$R" | jq -r '.recoveryCodes[0]')
expect "login now asks for a code" '.twoFactorRequired == true and (.token == null)' "$(call POST /api/auth/login '{"email":"owner@example.com","password":"correct horse battery staple"}')"
expect "login with a recovery code" '.token | length > 20' "$(call POST /api/auth/login "{\"email\":\"owner@example.com\",\"password\":\"correct horse battery staple\",\"code\":\"$RECOVERY\"}")"

echo "plaid (no keys configured here)"
expect "plaid status reports not configured" '.configured == false' "$(call GET /api/plaid/status)"
call POST /api/plaid/link-token '{}' >/dev/null
[[ $STATUS == 502 ]] && ok "link token without keys gives a clear error" || fail "plaid without keys" "status $STATUS"

echo "$PASS checks passed"
