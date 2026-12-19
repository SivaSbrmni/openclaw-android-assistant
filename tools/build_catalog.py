#!/usr/bin/env python3
"""Build the Mobile Dev Station provider catalog seed from the AnyClaw/OpenClaw repo.

Usage: python3 -I build_catalog.py <repo_dir> <key_links.json> <out_dir>

Reads  <repo_dir>/extensions/*/openclaw.plugin.json  (modelCatalog, providerAuthChoices, setup)
Merges <key_links.json>  (curated key-creation pages with a verification status)
Writes <out_dir>/catalog-seed.json and <out_dir>/catalog-report.md

Rules that protect users from wrong prices:
  * a model with no input and no output price is "not_listed", never $0
  * every key link carries a status: confirmed | repo-docs | unverified | missing
  * key links must be https and are reduced to a host for the allowlist
"""
import glob
import json
import os
import subprocess
import sys
from datetime import date
from urllib.parse import urlparse


def title(pid):
    return pid.replace("-", " ").title()


def tier(out_price):
    if out_price is None:
        return None
    if out_price < 1:
        return "budget"
    if out_price < 8:
        return "standard"
    return "premium"


def main(repo, links_path, out_dir):
    links = json.load(open(links_path))
    os.makedirs(out_dir, exist_ok=True)
    try:
        commit = subprocess.run(["git", "-C", repo, "rev-parse", "--short", "HEAD"],
                                capture_output=True, text=True, check=True).stdout.strip()
    except Exception:
        commit = "unknown"

    providers = {}
    for path in sorted(glob.glob(os.path.join(repo, "extensions", "*", "openclaw.plugin.json"))):
        try:
            manifest = json.load(open(path))
        except Exception:
            continue
        catalog = manifest.get("modelCatalog", {}) or {}
        choices = manifest.get("providerAuthChoices", []) or []
        env = {p["id"]: p.get("envVars", []) for p in (manifest.get("setup", {}) or {}).get("providers", [])}
        pricing = (manifest.get("modelPricing", {}) or {}).get("providers", {}) or {}
        discovery = catalog.get("discovery", {}) or {}
        for pid, pv in (catalog.get("providers", {}) or {}).items():
            group = next((c.get("groupLabel") for c in choices if c.get("provider") == pid), None)
            methods = sorted({c.get("method") for c in choices if c.get("provider") == pid and c.get("method")})
            models = []
            for m in pv.get("models", []) or []:
                c = m.get("cost") or {}
                listed = (c.get("input") or 0) > 0 or (c.get("output") or 0) > 0
                models.append({
                    "id": m.get("id"),
                    "name": m.get("name") or m.get("id"),
                    "contextWindow": m.get("contextWindow"),
                    "maxTokens": m.get("maxTokens"),
                    "input": m.get("input", ["text"]),
                    "reasoning": bool(m.get("reasoning")),
                    "priceStatus": "listed" if listed else "not_listed",
                    "usdPerMillionTokens": {
                        "input": c.get("input"), "output": c.get("output"),
                        "cacheRead": c.get("cacheRead"), "cacheWrite": c.get("cacheWrite"),
                    } if listed else None,
                    "tier": tier(c.get("output")) if listed else None,
                })
            default = pv.get("defaultModel")
            if default and "/" in default and not any(x["id"] == default for x in models):
                short = default.split("/", 1)[1]
                if any(x["id"] == short for x in models):
                    default = short
            link = links.get(pid, {})
            providers[pid] = {
                "id": pid,
                "name": group or title(pid),
                "apiType": pv.get("api"),
                "baseUrls": [pv["baseUrl"]] if pv.get("baseUrl") else [],
                "authMethods": methods or ["api-key"],
                "envVars": env.get(pid, []),
                "defaultModel": default,
                "keyUrl": link.get("keyUrl"),
                "keyUrlStatus": link.get("status", "missing"),
                "keyUrlSource": link.get("source"),
                "note": link.get("note"),
                "pricingSources": pricing.get(pid, {}),
                "discovery": discovery.get(pid),
                "models": models,
            }

    # Providers that the repo handles at runtime (no static model list) but we want at launch.
    for pid, link in links.items():
        if pid not in providers and link.get("addIfMissing"):
            providers[pid] = {
                "id": pid, "name": link.get("name", title(pid)), "apiType": link.get("apiType", "openai-completions"),
                "baseUrls": link.get("baseUrls", []), "authMethods": link.get("authMethods", ["api-key"]),
                "envVars": link.get("envVars", []), "defaultModel": None,
                "keyUrl": link.get("keyUrl"), "keyUrlStatus": link.get("status", "missing"),
                "keyUrlSource": link.get("source"), "note": link.get("note"),
                "pricingSources": {}, "discovery": "runtime", "models": [],
            }

    # Safety: key links must be https.
    for p in providers.values():
        if p["keyUrl"]:
            u = urlparse(p["keyUrl"])
            assert u.scheme == "https" and u.netloc, f"bad key link for {p['id']}: {p['keyUrl']}"
            p["keyUrlHost"] = u.netloc

    out = {
        "schemaVersion": 1,
        "generatedOn": str(date.today()),
        "source": {"repo": "OpenClawAndroid/openclaw-android-assistant", "commit": commit},
        "priceUnit": "USD per million tokens",
        "providers": sorted(providers.values(), key=lambda p: p["id"]),
    }
    with open(os.path.join(out_dir, "catalog-seed.json"), "w") as f:
        json.dump(out, f, indent=1, ensure_ascii=False)

    ps = out["providers"]
    ms = [m for p in ps for m in p["models"]]
    status = {}
    for p in ps:
        status[p["keyUrlStatus"]] = status.get(p["keyUrlStatus"], 0) + 1
    lines = [
        f"# Catalog seed report ({out['generatedOn']}, repo commit {commit})",
        f"- providers: {len(ps)}; models: {len(ms)}; priced: {sum(m['priceStatus']=='listed' for m in ms)}; not listed: {sum(m['priceStatus']!='listed' for m in ms)}",
        f"- key links by status: {status}",
        f"- providers without a default model: {[p['id'] for p in ps if not p['defaultModel'] and p['models']]}",
        f"- providers with no priced model: {[p['id'] for p in ps if p['models'] and not any(m['priceStatus']=='listed' for m in p['models'])]}",
        f"- providers without a key link: {len([p for p in ps if not p['keyUrl']])}",
    ]
    open(os.path.join(out_dir, "catalog-report.md"), "w").write("\n".join(lines) + "\n")
    print("\n".join(lines))


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    main(*sys.argv[1:])
