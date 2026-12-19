"""Fault primitives. Each one is reversible and is recorded with its exact wall-clock time in the ground truth."""
import json
import os
import subprocess
import time

from . import api

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", ".."))
COMPOSE = os.path.join(ROOT, "platform", "compose")
STATE = os.path.join(ROOT, "chaos-lab", ".state")
DEPLOYS = os.path.join(STATE, "deploys.jsonl")


def compose(*args, override=None):
    files = ["-f", os.path.join(COMPOSE, "docker-compose.yml"), "-f", os.path.join(COMPOSE, "docker-compose.chaos.yml")]
    if override:
        files += ["-f", override]
    return subprocess.run(["docker", "compose", *files, *args], cwd=COMPOSE, check=True, capture_output=True, text=True)


def container(service):
    return f"core-banking-{service}-1"


def pause(service):
    subprocess.run(["docker", "pause", container(service)], check=True, capture_output=True)


def unpause(service):
    subprocess.run(["docker", "unpause", container(service)], check=True, capture_output=True)


def stop(service):
    subprocess.run(["docker", "stop", container(service)], check=True, capture_output=True)


def start(service):
    subprocess.run(["docker", "start", container(service)], check=True, capture_output=True)


def latency(proxy, ms, jitter=0):
    s, b = api.call("POST", f"{api.TOXI}/proxies/{proxy}/toxics",
                    {"name": f"{proxy}_latency", "type": "latency", "stream": "downstream", "toxicity": 1.0,
                     "attributes": {"latency": ms, "jitter": jitter}})
    assert s == 200, (s, b)


def clear(proxy):
    s, b = api.call("GET", f"{api.TOXI}/proxies/{proxy}/toxics")
    for t in b or []:
        api.call("DELETE", f"{api.TOXI}/proxies/{proxy}/toxics/{t['name']}")


def deploy(service, version, env=None, note=""):
    """Redeploys a service with changed environment and writes a deploy record, as a CD system would.
    The record carries the config diff, because in real life the diff is in git."""
    os.makedirs(STATE, exist_ok=True)
    override = os.path.join(STATE, f"override-{service}.yml")
    env = env or {}
    with open(override, "w") as f:
        f.write(f"services:\n  {service}:\n    environment:\n      SERVICE_VERSION: \"{version}\"\n")
        for k, v in env.items():
            f.write(f"      {k}: \"{v}\"\n")
    started = time.time()
    compose("up", "-d", "--no-deps", "--wait", service, override=override)
    record = {"ts": started, "finished": time.time(), "service": service, "version": version, "author": "ci-bot",
              "pipeline": "deploy-" + service, "config_diff": {k: {"to": v} for k, v in env.items()}, "note": note}
    with open(DEPLOYS, "a") as f:
        f.write(json.dumps(record) + "\n")
    return record


def reset_all():
    """Back to a clean steady state between scenarios."""
    for p in ("transfer_to_account", "transfer_to_ledger", "transfer_to_risk"):
        clear(p)
    for svc in ("kafka", "risk-stub"):
        subprocess.run(["docker", "unpause", container(svc)], capture_output=True)
        subprocess.run(["docker", "start", container(svc)], capture_output=True)
    for f in os.listdir(STATE) if os.path.isdir(STATE) else []:
        if f.startswith("override-"):
            os.remove(os.path.join(STATE, f))
    compose("up", "-d", "--wait", "account-service", "ledger-service", "transfer-service")
