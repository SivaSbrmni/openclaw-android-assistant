# Mobile Dev Station provider catalog

`catalog-seed.json` is the offline seed bundled with the Android app. It is
generated from the pinned OpenClaw manifests and the curated key-link list.

The catalog deliberately distinguishes an unknown price from a free model:
models without a verified input or output price use `priceStatus: not_listed`
and never display `$0`.
