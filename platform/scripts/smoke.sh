#!/usr/bin/env bash
# End-to-end smoke test of the core slice through public APIs only: two synthetic customers, one transfer,
# then checks that metrics, traces and logs arrived. Needs: curl, python3. Run after `stack.sh up`.
set -euo pipefail
cd "$(dirname "$0")/../compose"
set -a; . ./.env; set +a
KC=http://localhost:8180/realms/core-banking/protocol/openid-connect/token
ACC=http://localhost:8081/api/v1; LED=http://localhost:8082/api/v1; TRF=http://localhost:8083/api/v1
j() { python3 -c "import json,sys; d=json.load(sys.stdin); print(eval(sys.argv[1]))" "$1"; }
uuid() { python3 -c "import uuid; print(uuid.uuid4())"; }

ops=$(curl -sf -u "ops-console:$OPS_CLIENT_SECRET" -d grant_type=client_credentials $KC | j 'd["access_token"]')
c1=$(curl -sf -d grant_type=password -d client_id=mobile-app -d username=demo-customer-1 -d "password=$DEMO_USER_PASSWORD" $KC | j 'd["access_token"]')
c2=$(curl -sf -d grant_type=password -d client_id=mobile-app -d username=demo-customer-2 -d "password=$DEMO_USER_PASSWORD" $KC | j 'd["access_token"]')
p1=0b9f6c1e-4d2a-4e8b-9a51-6c2f0e7d3a11; p2=5e3a8d47-91c2-4f6b-b0d8-2a7c9e1f4b22

open_acc() { curl -sf -X POST "$ACC/accounts" -H "Authorization: Bearer $1" -H "Idempotency-Key: $(uuid)" \
  -H 'Content-Type: application/json' -d "{\"partyId\":\"$2\",\"accountType\":\"CURRENT\",\"currency\":\"GBP\"}" | j 'd["accountId"]'; }
a1=$(open_acc "$c1" $p1); a2=$(open_acc "$c2" $p2)
for a in $a1 $a2; do
  curl -sf -X POST "$ACC/accounts/$a/activate" -H "Authorization: Bearer $ops" -H "Idempotency-Key: $(uuid)" >/dev/null
  curl -sf -X PUT "$LED/accounts/$a" -H "Authorization: Bearer $ops" -H 'Content-Type: application/json' -d '{"kind":"CUSTOMER","currency":"GBP"}' >/dev/null
done
funding=$(uuid)
curl -sf -X PUT "$LED/accounts/$funding" -H "Authorization: Bearer $ops" -H 'Content-Type: application/json' -d '{"kind":"INTERNAL","currency":"GBP"}' >/dev/null
curl -sf -X POST "$LED/postings" -H "Authorization: Bearer $ops" -H 'Content-Type: application/json' -d "{\"postingKey\":\"fund-$(uuid)\",\"currency\":\"GBP\",\"legs\":[
 {\"accountId\":\"$funding\",\"side\":\"DEBIT\",\"amountMinor\":100000,\"currency\":\"GBP\"},
 {\"accountId\":\"$a1\",\"side\":\"CREDIT\",\"amountMinor\":100000,\"currency\":\"GBP\"}]}" >/dev/null

t=$(curl -sf -X POST "$TRF/transfers" -H "Authorization: Bearer $c1" -H "Idempotency-Key: $(uuid)" -H 'Content-Type: application/json' \
  -H "X-Correlation-Id: smoke-$(date +%s)" -d "{\"debitAccountId\":\"$a1\",\"creditAccountId\":\"$a2\",\"amountMinor\":2500,\"currency\":\"GBP\",\"reference\":\"Smoke test\"}")
status=$(echo "$t" | j 'd["status"]'); tid=$(echo "$t" | j 'd["transferId"]')
b1=$(curl -sf "$LED/accounts/$a1/balance" -H "Authorization: Bearer $ops" | j 'd["balanceMinor"]')
b2=$(curl -sf "$LED/accounts/$a2/balance" -H "Authorization: Bearer $ops" | j 'd["balanceMinor"]')
echo "transfer $tid status=$status balances: payer=$b1 payee=$b2"
[ "$status" = COMPLETED ] && [ "$b1" = 97500 ] && [ "$b2" = 2500 ] || { echo "FAIL: money flow"; exit 1; }

echo "waiting for telemetry..."; sleep 25
m=$(curl -sf 'http://localhost:9090/api/v1/query?query=sum(banking_transfer_outcomes_total)' | j 'd["data"]["result"][0]["value"][1]')
tr=$(curl -sf "http://localhost:3200/api/search?tags=service.name%3Dtransfer-service&limit=5" | j 'len(d.get("traces",[]))')
lg=$(curl -sfG http://localhost:3100/loki/api/v1/query_range --data-urlencode "query={service_name=\"transfer-service\"} |= \"$tid\"" --data-urlencode "since=10m" | j 'sum(len(s["values"]) for s in d["data"]["result"])')
echo "prometheus transfer outcomes=$m, tempo traces=$tr, loki lines for transfer=$lg"
[ "$tr" -gt 0 ] && [ "$lg" -gt 0 ] || { echo "FAIL: telemetry"; exit 1; }
echo "SMOKE OK"
