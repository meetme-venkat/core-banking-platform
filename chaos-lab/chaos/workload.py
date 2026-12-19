"""Steady synthetic traffic: customers move money between their accounts and each other's.
Every result is written to a JSONL file that becomes part of the sealed ground truth (client-side impact)."""
import json
import random
import threading
import time

from . import api

CUSTOMERS = {
    "demo-customer-1": "0b9f6c1e-4d2a-4e8b-9a51-6c2f0e7d3a11",
    "demo-customer-2": "5e3a8d47-91c2-4f6b-b0d8-2a7c9e1f4b22",
}


def seed(tokens, accounts_per_customer=4, funding_minor=50_000_000):
    """Opens, activates and funds accounts for the synthetic customers. Returns {account_id: username}."""
    ops = tokens.get("ops")
    funding = api.new_key()
    s, b = api.call("PUT", f"{api.LEDGER}/accounts/{funding}", {"kind": "INTERNAL", "currency": "GBP"}, ops)
    assert s in (200, 201), (s, b)
    owners = {}
    for user, party in CUSTOMERS.items():
        for _ in range(accounts_per_customer):
            s, b = api.call("POST", f"{api.ACCOUNT}/accounts", {"partyId": party, "accountType": "CURRENT", "currency": "GBP"},
                            tokens.get(user), {"Idempotency-Key": api.new_key()})
            assert s == 201, (s, b)
            acc = b["accountId"]
            s, b = api.call("POST", f"{api.ACCOUNT}/accounts/{acc}/activate", None, ops, {"Idempotency-Key": api.new_key()})
            assert s == 200, (s, b)
            s, b = api.call("PUT", f"{api.LEDGER}/accounts/{acc}", {"kind": "CUSTOMER", "currency": "GBP"}, ops)
            assert s in (200, 201), (s, b)
            s, b = api.call("POST", f"{api.LEDGER}/postings", {"postingKey": "seed-" + api.new_key(), "currency": "GBP", "legs": [
                {"accountId": funding, "side": "DEBIT", "amountMinor": funding_minor, "currency": "GBP"},
                {"accountId": acc, "side": "CREDIT", "amountMinor": funding_minor, "currency": "GBP"}]}, ops)
            assert s == 201, (s, b)
            owners[acc] = user
    return owners


class Workload:
    def __init__(self, tokens, owners, out_path, threads=8, pause=0.15, nsf_rate=0.02, seed_value=None):
        self.tokens, self.owners, self.out_path = tokens, owners, out_path
        self.threads, self.pause, self.nsf_rate = threads, pause, nsf_rate
        self.rand = random.Random(seed_value)
        self._stop = threading.Event()
        self._lock = threading.Lock()
        self._workers = []

    def start(self):
        self._out = open(self.out_path, "a")
        for i in range(self.threads):
            t = threading.Thread(target=self._run, name=f"workload-{i}", daemon=True)
            t.start()
            self._workers.append(t)

    def stop(self):
        self._stop.set()
        for t in self._workers:
            t.join(timeout=30)
        self._out.close()

    def _run(self):
        accounts = list(self.owners)
        while not self._stop.is_set():
            with self._lock:
                debit, credit = self.rand.sample(accounts, 2)
                r = self.rand.random()
                # mostly ordinary amounts; a few above any balance (insufficient funds); a very few large enough for risk review
                amount = 90_000_000 if r < self.nsf_rate else 150_000_000 if r < self.nsf_rate + 0.005 else self.rand.randint(100, 50_000)
            started = time.time()
            s, b = api.call("POST", f"{api.TRANSFER}/transfers",
                            {"debitAccountId": debit, "creditAccountId": credit, "amountMinor": amount, "currency": "GBP"},
                            self.tokens.get(self.owners[debit]), {"Idempotency-Key": api.new_key()}, timeout=15)
            rec = {"ts": started, "latency_ms": int((time.time() - started) * 1000), "http": s, "amountMinor": amount,
                   "transferId": b.get("transferId") if isinstance(b, dict) else None,
                   "status": b.get("status") if isinstance(b, dict) else None,
                   "failureCode": (b.get("failureCode") or b.get("errorCode")) if isinstance(b, dict) else str(b)[:120]}
            with self._lock:
                self._out.write(json.dumps(rec) + "\n")
            self._stop.wait(self.pause)
