#!/bin/sh
# One Postgres server, one database and one login per service (ADR-007): no service can read another's tables.
set -eu
for svc in account ledger transfer; do
  pw_var=$(echo "${svc}_DB_PASSWORD" | tr '[:lower:]' '[:upper:]')
  pw=$(eval echo "\$$pw_var")
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" <<SQL
CREATE ROLE ${svc}_service LOGIN PASSWORD '${pw}';
CREATE DATABASE ${svc}s OWNER ${svc}_service;
REVOKE CONNECT ON DATABASE ${svc}s FROM PUBLIC;
SQL
done
