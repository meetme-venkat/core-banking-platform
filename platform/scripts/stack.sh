#!/usr/bin/env bash
# up: build the three service jars and start the stack. down: stop it and delete its data.
set -euo pipefail
root="$(cd "$(dirname "$0")/../.." && pwd)"
files=(-f "$root/platform/compose/docker-compose.yml")
[ "${COMPOSE_CHAOS:-0}" = 1 ] && files+=(-f "$root/platform/compose/docker-compose.chaos.yml")
case "${1:-up}" in
  up)
    [ -f "$root/platform/compose/.env" ] || { echo "Copy platform/compose/.env.example to .env and set the values"; exit 1; }
    for s in account ledger transfer; do (cd "$root/services/$s-service" && mvn -B -q package -DskipTests); done
    docker compose "${files[@]}" up -d --build --wait ;;
  down) docker compose "${files[@]}" down -v ;;
  *) echo "usage: stack.sh up|down"; exit 2 ;;
esac
