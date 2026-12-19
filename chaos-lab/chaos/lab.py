"""Runs one chaos scenario against the local stack and writes an evidence bundle with a sealed ground truth.

    python -m chaos.lab run scenarios/ledger-latency.yaml
    python -m chaos.lab run-all

Bundle layout (what the RCA agent may read):    bundles/<id>/{incident.json, alerts.json, deploys.json,
    metrics/*.csv, logs.jsonl, traces/, manifest.json}
Sealed (only the scorer reads it):             bundles/<id>/sealed/{truth.json, workload.jsonl.gz}
"""
import glob
import hashlib
import json
import os
import subprocess
import sys
import time

import yaml

from . import api, collect, faults, workload

LAB = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))


def sql(db, query):
    r = subprocess.run(["docker", "exec", faults.container("postgres"), "psql", "-U", "postgres", "-d", db, "-tAF", "|", "-c", query],
                       check=True, capture_output=True, text=True)
    return [line.split("|") for line in r.stdout.strip().splitlines() if line]


def iso(t):
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(t))


def run(path, tokens, owners):
    sc = yaml.safe_load(open(path))
    bundle = os.path.join(LAB, "bundles", sc["id"])
    sealed = os.path.join(bundle, "sealed")
    if os.path.exists(bundle):
        subprocess.run(["rm", "-rf", bundle], check=True)
    os.makedirs(sealed)
    print(f"[{sc['id']}] reset and baseline {sc.get('baseline_seconds', 60)}s", flush=True)
    faults.reset_all()
    _settle(sc["id"])
    window_start = time.time()
    deploys_before = _deploy_count()
    load = workload.Workload(tokens, owners, os.path.join(sealed, "workload.jsonl"), threads=sc.get("threads", 8))
    load.start()
    time.sleep(sc.get("baseline_seconds", 60))

    first = min([s["at"] for s in sc["steps"]] + [0])
    fault_start = time.time() - first  # step at 0 happens -first seconds from now
    executed = []
    for step in sorted(sc["steps"], key=lambda s: s["at"]):
        wait = fault_start + step["at"] - time.time()
        if wait > 0:
            time.sleep(wait)
        t = time.time()
        result = _apply(step)
        executed.append({"at": iso(t), "action": step["action"], **{k: v for k, v in step.items() if k not in ("at", "action")},
                         **({"deploy": result} if isinstance(result, dict) else {})})
        print(f"[{sc['id']}] {iso(t)} {step['action']} {step.get('target', step.get('proxy', step.get('service', '')))}", flush=True)
    fault_end = time.time()
    time.sleep(sc.get("cooldown_seconds", 60))
    load.stop()
    time.sleep(20)  # let the last scrapes, spans and log lines land
    window_end = time.time()

    stats = collect.collect(bundle, window_start, window_end)
    _gzip(os.path.join(bundle, "logs.jsonl"))  # bundles are committed as the benchmark; plain logs are ~15 MB each
    if os.path.exists(os.path.join(sealed, "workload.jsonl")):
        _gzip(os.path.join(sealed, "workload.jsonl"))
    deploys = [json.loads(l) for l in open(faults.DEPLOYS)][deploys_before:] if os.path.exists(faults.DEPLOYS) else []
    with open(os.path.join(bundle, "deploys.json"), "w") as f:
        json.dump([{**d, "ts": iso(d["ts"]), "finished": iso(d["finished"])} for d in deploys], f, indent=1)
    paged_at = fault_start + sc.get("page_after_seconds", 60)
    incident = {"id": sc["id"], "pagedAt": iso(paged_at), "source": sc["trigger"]["source"], "text": sc["trigger"]["text"],
                "window": {"start": iso(window_start), "end": iso(window_end)},
                "environment": "core-banking local stack (compose)", "services": ["account-service", "ledger-service", "transfer-service"]}
    with open(os.path.join(bundle, "incident.json"), "w") as f:
        json.dump(incident, f, indent=1)

    truth = {"scenario": sc["id"], "title": sc["title"], **sc["truth"],
             "fault": {"start": iso(fault_start), "end": iso(fault_end), "steps": executed},
             "impact": _impact(window_start, window_end), "evidence_stats": stats}
    truth_bytes = json.dumps(truth, indent=1, sort_keys=True).encode()
    with open(os.path.join(sealed, "truth.json"), "wb") as f:
        f.write(truth_bytes)
    files = sorted(p[len(bundle) + 1:] for p in glob.glob(os.path.join(bundle, "**", "*"), recursive=True)
                   if os.path.isfile(p) and "/sealed/" not in p and not p.endswith("manifest.json"))
    with open(os.path.join(bundle, "manifest.json"), "w") as f:
        json.dump({"id": sc["id"], "createdAt": iso(time.time()), "files": files,
                   "truthSha256": hashlib.sha256(truth_bytes).hexdigest(),
                   "note": "sealed/ holds the ground truth; an investigator must not read it"}, f, indent=1)
    print(f"[{sc['id']}] bundle written: {stats}; impact {truth['impact']['transfers']}", flush=True)
    faults.reset_all()


def _apply(step):
    a = step["action"]
    if a == "latency":
        return faults.latency(step["proxy"], step["ms"], step.get("jitter", 0))
    if a == "clear":
        return faults.clear(step["proxy"])
    if a in ("pause", "unpause", "stop", "start"):
        return getattr(faults, a)(step["target"])
    if a == "deploy":
        return faults.deploy(step["service"], step["version"], step.get("env"), step.get("note", ""))
    raise ValueError("unknown action " + a)


def _impact(start, end):
    rows = sql("transfers", f"""SELECT status, COALESCE(failure_code, '-'), count(*) FROM transfers
               WHERE created_at BETWEEN to_timestamp({start}) AND to_timestamp({end}) GROUP BY 1, 2 ORDER BY 3 DESC""")
    unknown_now = sql("transfers", "SELECT count(*) FROM transfers WHERE status IN ('POSTING_UNKNOWN','RISK_APPROVED','REQUESTED','VALIDATED')")
    completed_without_posting = sql("transfers", "SELECT count(*) FROM transfers WHERE status = 'COMPLETED' AND posting_id IS NULL")
    unbalanced = sql("ledgers", """SELECT count(*) FROM (SELECT p.posting_id FROM postings p JOIN ledger_entries e USING (posting_id)
                     GROUP BY p.posting_id HAVING sum(CASE WHEN side='DEBIT' THEN amount_minor ELSE -amount_minor END) <> 0) x""")
    duplicate_postings = sql("ledgers", "SELECT count(*) FROM (SELECT posting_key FROM postings GROUP BY 1 HAVING count(*) > 1) x")
    return {"transfers": [{"status": r[0], "failureCode": None if r[1] == "-" else r[1], "count": int(r[2])} for r in rows],
            "openTransfersAtEnd": int(unknown_now[0][0]), "completedWithoutPosting": int(completed_without_posting[0][0]),
            "ledgerUnbalancedPostings": int(unbalanced[0][0]), "ledgerDuplicatePostingKeys": int(duplicate_postings[0][0])}


def _gzip(path):
    import gzip
    import shutil
    with open(path, "rb") as src, gzip.open(path + ".gz", "wb", compresslevel=9) as dst:
        shutil.copyfileobj(src, dst)
    os.remove(path)


def _settle(name, limit=420):
    """Waits until the previous scenario's leftovers are gone (unsettled transfers, unpublished outbox rows), so each
    bundle starts from a clean baseline. Gives up after `limit` seconds and says so; the bundle then shows the backlog."""
    deadline = time.time() + limit
    while True:
        open_transfers = int(sql("transfers", "SELECT count(*) FROM transfers WHERE status IN "
                                              "('POSTING_UNKNOWN','RISK_APPROVED','REQUESTED','VALIDATED')")[0][0])
        outbox = sum(int(sql(db, "SELECT count(*) FROM outbox_events WHERE published_at IS NULL")[0][0])
                     for db in ("accounts", "ledgers", "transfers"))
        if open_transfers == 0 and outbox < 50:
            return
        if time.time() > deadline:
            print(f"[{name}] WARNING: not settled after {limit}s (open transfers {open_transfers}, outbox {outbox})", flush=True)
            return
        time.sleep(5)


def _deploy_count():
    return sum(1 for _ in open(faults.DEPLOYS)) if os.path.exists(faults.DEPLOYS) else 0


def main(argv):
    api.load_env(os.path.join(faults.COMPOSE, ".env"))
    tokens = api.Tokens()
    owners = workload.seed(tokens)
    paths = sorted(glob.glob(os.path.join(LAB, "scenarios", "*.yaml"))) if argv[0] == "run-all" else argv[1:]
    for p in paths:
        run(p, tokens, owners)


if __name__ == "__main__":
    main(sys.argv[1:] or ["run-all"])
