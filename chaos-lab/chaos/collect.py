"""Exports the evidence an on-call engineer would have for a time window, into a self-contained bundle.
Nothing here knows the answer: it pulls the same queries for every scenario."""
import csv
import json
import os
import time
import urllib.parse

from . import api

# One list for every scenario, so the evidence itself never hints at the cause.
METRICS = {
    "up": 'up{job="core-banking"}',
    "transfer_outcomes_rate": "sum by (outcome) (rate(banking_transfer_outcomes_total[1m]))",
    "transfer_failures_rate": "sum by (failureCode) (rate(banking_transfer_failures_total[1m]))",
    "transfer_posting_unknown": "max(banking_transfer_posting_unknown)",
    "outbox_pending": "max by (service) (banking_outbox_pending)",
    "outbox_oldest_age_seconds": "max by (service) (banking_outbox_oldest_age_seconds)",
    "ledger_invariant_violations": "max by (invariant) (banking_ledger_invariant_violations)",
    "circuit_breaker_state": 'max by (name, state) (resilience4j_circuitbreaker_state)',
    "http_server_p99_seconds": "histogram_quantile(0.99, sum by (service, uri, le) (rate(http_server_requests_seconds_bucket[1m])))",
    "http_server_5xx_rate": 'sum by (service, uri) (rate(http_server_requests_seconds_count{status=~"5.."}[1m]))',
    "http_server_rate": "sum by (service) (rate(http_server_requests_seconds_count[1m]))",
    "http_client_p99_seconds": "histogram_quantile(0.99, sum by (service, client_name, le) (rate(http_client_requests_seconds_bucket[1m])))",
    "http_client_errors_rate": 'sum by (service, client_name, outcome) (rate(http_client_requests_seconds_count{outcome!="SUCCESS"}[1m]))',
    "db_pool_active": "max by (service) (hikaricp_connections_active)",
    "db_pool_pending": "max by (service) (hikaricp_connections_pending)",
    "db_pool_max": "max by (service) (hikaricp_connections_max)",
    "db_connection_timeouts_rate": "sum by (service) (rate(hikaricp_connections_timeout_total[1m]))",
    "jvm_process_cpu": "max by (service) (process_cpu_usage)",
}


def collect(out_dir, start, end, step="10s"):
    os.makedirs(os.path.join(out_dir, "metrics"), exist_ok=True)
    for name, q in METRICS.items():
        s, b = api.call("GET", f"{api.PROM}/api/v1/query_range?" + urllib.parse.urlencode(
            {"query": q, "start": start, "end": end, "step": step}), timeout=30)
        with open(os.path.join(out_dir, "metrics", name + ".csv"), "w", newline="") as f:
            w = csv.writer(f)
            w.writerow(["timestamp", "labels", "value"])
            for series in (b or {}).get("data", {}).get("result", []) if s == 200 else []:
                labels = ",".join(f"{k}={v}" for k, v in sorted(series["metric"].items()) if k not in ("job", "instance"))
                for ts, v in series["values"]:
                    w.writerow([time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime(float(ts))), labels, v])
    with open(os.path.join(out_dir, "metrics", "QUERIES.json"), "w") as f:
        json.dump(METRICS, f, indent=1)

    # alerts that fired in the window
    s, b = api.call("GET", f"{api.PROM}/api/v1/query_range?" + urllib.parse.urlencode(
        {"query": 'ALERTS{alertstate="firing"}', "start": start, "end": end, "step": step}), timeout=30)
    alerts = []
    for series in (b or {}).get("data", {}).get("result", []) if s == 200 else []:
        times = [float(t) for t, _ in series["values"]]
        alerts.append({"labels": series["metric"], "firstSeen": _iso(min(times)), "lastSeen": _iso(max(times))})
    _dump(os.path.join(out_dir, "alerts.json"), alerts)

    # logs: every service line in the window, oldest first, fetched per service in one-minute slices
    lines = []
    for svc in ("account-service", "ledger-service", "transfer-service"):
        t0 = int(start)
        while t0 < end:
            t1 = min(t0 + 60, int(end) + 1)
            cursor = t0 * 1_000_000_000
            while True:
                s, b = api.call("GET", f"{api.LOKI}/loki/api/v1/query_range?" + urllib.parse.urlencode(
                    {"query": f'{{service_name="{svc}"}}', "start": cursor, "end": t1 * 1_000_000_000, "limit": 5000,
                     "direction": "forward"}), timeout=120)
                batch = []
                for stream in (b or {}).get("data", {}).get("result", []) if s == 200 else []:
                    for ts, msg in stream["values"]:
                        batch.append((int(ts), stream["stream"], msg))
                lines.extend(batch)
                if len(batch) < 5000:
                    break
                cursor = max(x[0] for x in batch) + 1
            t0 = t1
    with open(os.path.join(out_dir, "logs.jsonl"), "w") as f:
        for ts, meta, msg in sorted(lines, key=lambda x: x[0]):
            keep = {k: v for k, v in meta.items() if k in ("service_name", "level", "logger_name", "correlationId",
                                                            "requestId", "traceId", "spanId", "errorCode", "operation")}
            f.write(json.dumps({"ts": _iso(ts / 1e9, ms=True), **keep, "message": msg}) + "\n")

    # traces: error traces and the slowest transfers
    traces = {}
    for q in ('{ status = error }', '{ resource.service.name = "transfer-service" && duration > 2s }'):
        s, b = api.call("GET", f"{api.TEMPO}/api/search?" + urllib.parse.urlencode(
            {"q": q, "start": int(start), "end": int(end), "limit": 30}), timeout=30)
        for t in (b or {}).get("traces", []) if s == 200 else []:
            traces[t["traceID"]] = {"traceId": t["traceID"], "root": t.get("rootServiceName"), "name": t.get("rootTraceName"),
                                    "start": _iso(int(t.get("startTimeUnixNano", 0)) / 1e9), "durationMs": t.get("durationMs"),
                                    "matched": q}
    os.makedirs(os.path.join(out_dir, "traces"), exist_ok=True)
    _dump(os.path.join(out_dir, "traces", "index.json"), list(traces.values()))
    for tid in list(traces)[:15]:
        s, b = api.call("GET", f"{api.TEMPO}/api/traces/{tid}", timeout=30)
        if s == 200:
            _dump(os.path.join(out_dir, "traces", tid + ".json"), _compact_trace(b))
    return {"metrics": len(METRICS), "alerts": len(alerts), "logLines": len(lines), "traces": len(traces)}


def _compact_trace(t):
    spans = []
    for batch in t.get("batches", t.get("resourceSpans", [])):
        svc = next((a["value"].get("stringValue") for a in batch["resource"]["attributes"] if a["key"] == "service.name"), "?")
        for ss in batch.get("scopeSpans", batch.get("instrumentationLibrarySpans", [])):
            for sp in ss["spans"]:
                attrs = {a["key"]: list(a["value"].values())[0] for a in sp.get("attributes", [])}
                spans.append({"service": svc, "name": sp["name"], "spanId": sp["spanId"], "parent": sp.get("parentSpanId"),
                              "startMs": int(sp["startTimeUnixNano"]) // 1_000_000,
                              "durationMs": (int(sp["endTimeUnixNano"]) - int(sp["startTimeUnixNano"])) // 1_000_000,
                              "status": sp.get("status", {}).get("code", "UNSET"),
                              "attributes": {k: v for k, v in attrs.items() if k in (
                                  "http.url", "url.full", "http.route", "http.status_code", "http.response.status_code",
                                  "error", "exception.type", "outcome", "status", "uri", "method", "client.name")}})
    return sorted(spans, key=lambda s: s["startMs"])


def _iso(t, ms=False):
    base = time.strftime("%Y-%m-%dT%H:%M:%S", time.gmtime(t))
    return base + (f".{int((t % 1) * 1000):03d}Z" if ms else "Z")


def _dump(path, obj):
    with open(path, "w") as f:
        json.dump(obj, f, indent=1)
