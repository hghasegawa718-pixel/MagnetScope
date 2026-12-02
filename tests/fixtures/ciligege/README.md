# CiLiGeGe fixtures

These are minimal slices of actual HTTP responses observed on 2026-11-03, not generated sample results. `provenance.json` records original and fixture hashes, actual final URLs, HTTP status, and extraction rules. `protocol-evidence.json` records the public detail component's BTIH contract and the actual HTTP 500 detail limitation.

`positive.html` preserves all 24 observed result cards and the station's displayed total. `empty.html` preserves the zero count plus the original inert Nuxt JSON. `shell.html` retains the homepage search form only. The remaining files retain visible server-error/challenge text only; `rate-limit.html` was observed on FileMood and is used as a generic rejection case, not evidence that CiLiGeGe returned 429.

Executable scripts, tracking, advertisements, cookies, CSRF tokens, and frontend configuration are excluded. The sole retained script has `type=application/json`; it is never evaluated.

Tests live in `tests/CiLiGeGeTest.java`. They exercise page-one result parsing, strict empty recognition, deduplication, malformed paths/data, unsupported pagination, request failures, and cancellation. No test accesses the network. Android runtime validation remains separate.
