"""Run after `forge build` in this directory to refresh the backend artifact."""
import json
from pathlib import Path

root = Path(__file__).resolve().parent
compiled = json.loads((root / "out/BatchEventRegistry.sol/BatchEventRegistry.json").read_text())
destination = root.parent / "src/main/resources/blockchain/BatchEventRegistry.json"
destination.parent.mkdir(parents=True, exist_ok=True)
destination.write_text(json.dumps({
    "compiler": "0.8.30",
    "bytecode": compiled["bytecode"]["object"],
    "runtimeBytecode": compiled["deployedBytecode"]["object"],
}, indent=2) + "\n")
