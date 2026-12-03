#!/usr/bin/env bash
# Database per service: every service gets its own database owned by its own login role.
# Run by the postgres image (/docker-entrypoint-initdb.d) only when the data directory is empty.
# Credentials come from .env via docker compose.
set -euo pipefail

create_service_database() {
  local db="$1" user="$2" password="$3"
  echo "Creating database ${db} owned by ${user}"
  # psql variables (:"name" = identifier, :'name' = literal) keep the values properly quoted
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
       -v db="$db" -v user="$user" -v password="$password" <<'SQL'
CREATE ROLE :"user" LOGIN PASSWORD :'password';
CREATE DATABASE :"db" OWNER :"user";
-- by default every role may connect to every database: only the owner may connect here
REVOKE ALL ON DATABASE :"db" FROM PUBLIC;
SQL
}

create_service_database product_db "$PRODUCT_DB_USER" "$PRODUCT_DB_PASSWORD"
create_service_database order_db "$ORDER_DB_USER" "$ORDER_DB_PASSWORD"
