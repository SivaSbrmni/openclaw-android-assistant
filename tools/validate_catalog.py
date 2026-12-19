#!/usr/bin/env python3
"""CI checks for the bundled Mobile Dev Station provider catalog."""
import json
import sys
from urllib.parse import urlparse


def main(path: str) -> None:
    with open(path, encoding="utf-8") as handle:
        catalog = json.load(handle)

    assert catalog["schemaVersion"] == 1
    providers = catalog["providers"]
    assert providers, "catalog must contain providers"
    ids = set()
    model_count = 0
    for provider in providers:
        provider_id = provider["id"]
        assert provider_id not in ids, f"duplicate provider: {provider_id}"
        ids.add(provider_id)
        if provider.get("keyUrl"):
            parsed = urlparse(provider["keyUrl"])
            assert parsed.scheme == "https" and parsed.netloc, f"unsafe key URL: {provider_id}"
            assert provider.get("keyUrlHost") == parsed.netloc, f"missing key host: {provider_id}"
        for model in provider.get("models", []):
            model_count += 1
            if model["priceStatus"] == "not_listed":
                assert model["usdPerMillionTokens"] is None
                assert model["tier"] is None
            else:
                prices = model["usdPerMillionTokens"]
                assert prices and (prices["input"] is not None or prices["output"] is not None)

    assert model_count, "catalog must contain models"
    print(f"Validated {len(providers)} providers and {model_count} models")


if __name__ == "__main__":
    if len(sys.argv) != 2:
        raise SystemExit("usage: validate_catalog.py catalog-seed.json")
    main(sys.argv[1])
