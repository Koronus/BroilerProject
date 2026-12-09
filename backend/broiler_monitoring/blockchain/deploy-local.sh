#!/bin/sh
# Usage: sh blockchain/deploy-local.sh from backend/broiler_monitoring.
# Deploys the bundled, compiled registry to the LOCAL Anvil node only.
set -eu
cd "$(dirname "$0")/.."
docker compose --profile blockchain up -d --wait anvil
bytecode=$(python3 -c 'import json; print(json.load(open("src/main/resources/blockchain/BatchEventRegistry.json"))["bytecode"])')
docker compose exec -T anvil cast send --rpc-url http://127.0.0.1:8545 \
  --unlocked --from 0xf39fd6e51aad88f6f4ce6ab8827279cfffb92266 --create "$bytecode"
printf '\nSet BLOCKCHAIN_MODE=LOCAL and BLOCKCHAIN_CONTRACT_ADDRESS to contractAddress above.\n'
printf 'Configure BLOCKCHAIN_PRIVATE_KEY using the matching Anvil development account (local testing only).\n'
