# 移花宫来源的真实页面与边界

`YihuagongSource` implements the existing SearchCore.Source contract. It reuses only
RotationSource.parseConfig / Config for the publisher's data literals and existing
FNV/xorshift rotation; it never executes the publisher's JavaScript. No shared
rotation code, source registration, MainActivity, manifest, build script or test
runner was changed by this branch.

## Verified public contract

- Publisher: https://xn--7ovz63g.com/ . Use the first generated origin only; no
  alternate-mirror retry. Configuration is refreshed after 30 minutes; the origin
  uses the current half-hour slot.
- Search: GET `/search-{UTF8-percent-encoded-query}-0-0-{page}.html`; the site's
  actual next-page link adds `?pager_direction=next&time_range=all`.
  Page 1 and page 2 were both independently fetched on 2026-11-12 and contain
  20 rows each, with additional identities on page 2. Published links also show
  later pages; exhaustive later-page/end-of-results behavior is not measured.
- Parse only the observed Yihuagong search document, explicit numeric count,
  `div.search_list article.zsky-result-row` and hash-bearing title anchors.
  Category decoration is removed; highlighted title text is preserved.
  Main, summary, count and result-list containers must be unique. Duplicate or
  conflicting structures are errors. Detail URLs are resolved against the
  actual query URL's validated HTTPS origin, ignoring any HTML base element.
- A true empty page needs **all three**: the summary count is zero, no result
  articles exist, and `section.zsky-empty-card` contains exactly the observed
  “没有找到匹配资源，可以尝试更换关键词或减少筛选条件。” message.
  Missing/contradictory markup, a challenge, or a malformed result is an error,
  never a fabricated zero.
- The historical first result's actual detail magnet matches its 40-hex path.
  List magnets are generated from that verified convention; they do not assert
  that metadata, peers or file bytes are currently obtainable.
- All source requests are spaced at least two seconds apart. HTTP errors and
  parser failures propagate, including 429/challenges; there is no account,
  Cookie/CSRF replay, form POST, script eval or bypass. SearchCore owns HTTPS,
  response size, timeouts and its existing normal redirect handling.

## Fixtures

The distributed HTML files are **inert minimal derivatives**, not raw server
responses. `provenance.json` maps every fixture to its original URL, preserved raw
path, raw bytes/SHA256 and derived bytes/SHA256. The eight original bodies and
the original receipts are preserved byte-for-byte outside this app source tree:
`work/source-evidence/yihuagong-20261112/raw/`.

Derived search fixtures keep only title, disabled inert search input, summary,
original result cards/metadata or the explicit empty marker. Scripts, styling,
ads, external resources, event handlers and CSRF fields are removed. The detail
fixture retains only the title and original magnet anchor in an inert body.
Publisher fixtures retain just CONFIG data in `script[type=text/plain]`, which
is non-executable and still exercises the existing data-literal parser. All
derived bodies are inert and contain no remotely loaded resource attributes.

`release-live-receipt.json` and `search-live-receipts.json` retain the original
four public GET metrics and explicitly identify the archived raw receipts;
their response hashes describe raw evidence. Use `provenance.json` for the
distributed derived hashes. The empty GET used no inherited browser/session
cookies. Minimization and regression testing made no new network requests.

The synthetic challenge and malformed/contradictory cases are explicitly created
by YihuagongTest mutations; they are not represented as real Yihuagong responses.
No claim is made about an independent backend or total global resource coverage.

## Dedicated verification

The existing JDK21 and jsoup/json jars are sufficient; no dependency install is
needed. Compile SearchCore.java, RotationSource.java, YihuagongSource.java and
tests/YihuagongTest.java into an isolated classes directory, then run:

`org.magnetscope.app.YihuagongTest tests/fixtures/yihuagong`

Pass the fixture path relative to the actual working directory.
`test-result.json` retains the initial dedicated JVM result;
`test-hardening-result.json` records the final 37-check pass after request-origin
and unique-container hardening; `test-inert-fixture-result.json` records the
37-check rerun against the inert derived fixtures. These tests verify parsers, saved-page contracts, query
routes, cancellation, rate spacing and failure handling. They do not constitute
Android UI/Flud or complete content-download tests. Root owns registration,
shared runner integration and APK build.

