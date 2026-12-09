#!/bin/sh
# Usage: sh blockchain/test-integration.sh [Maven options]
# Starts disposable PostgreSQL/Anvil containers on random loopback ports.
set -eu
cd "$(dirname "$0")/.."
postgres_id=
anvil_id=
cleanup() {
  if [ -n "$anvil_id" ]; then docker rm -f "$anvil_id" >/dev/null 2>&1 || true; fi
  if [ -n "$postgres_id" ]; then docker rm -f "$postgres_id" >/dev/null 2>&1 || true; fi
}
trap cleanup EXIT
trap 'exit 130' INT TERM
postgres_id=$(docker run --rm -d -e POSTGRES_DB=broiler_blockchain_test \
  -e POSTGRES_USER=broiler_test -e POSTGRES_PASSWORD=broiler_test \
  -p 127.0.0.1::5432 postgres:16)
anvil_id=$(docker run --rm -d --entrypoint anvil -p 127.0.0.1::8545 \
  ghcr.io/foundry-rs/foundry:v1.5.1 --host 0.0.0.0 --chain-id 31337 --silent)
postgres_port=$(docker inspect --format '{{(index (index .NetworkSettings.Ports "5432/tcp") 0).HostPort}}' "$postgres_id")
anvil_port=$(docker inspect --format '{{(index (index .NetworkSettings.Ports "8545/tcp") 0).HostPort}}' "$anvil_id")
attempt=0
until docker exec "$postgres_id" pg_isready -U broiler_test >/dev/null 2>&1 \
  && docker exec "$anvil_id" cast block-number --rpc-url http://127.0.0.1:8545 >/dev/null 2>&1; do
  attempt=$((attempt + 1))
  if [ "$attempt" -ge 40 ]; then printf 'Test containers did not become ready\n' >&2; exit 1; fi
  sleep 1
done
export BROILER_BLOCKCHAIN_IT=true
export BLOCKCHAIN_TEST_DATABASE_URL="jdbc:postgresql://127.0.0.1:$postgres_port/broiler_blockchain_test"
export BLOCKCHAIN_TEST_RPC_URL="http://127.0.0.1:$anvil_port"
export SPRING_DATASOURCE_URL="$BLOCKCHAIN_TEST_DATABASE_URL"
export SPRING_DATASOURCE_USERNAME=broiler_test SPRING_DATASOURCE_PASSWORD=broiler_test
export BLOCKCHAIN_MODE=DISABLED SENSOR_SIMULATION_ENABLED=false
export TELEMETRY_INFLUX_URL=http://127.0.0.1:1
sh ./mvnw -B -ntp "$@" test
