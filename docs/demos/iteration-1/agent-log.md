# Listing demo: attempt log and results (2026-11-01, UTC)

Raw machine log: log.jsonl (one line per validate/submit call, with HTTP code, Idempotency-Key, codes, response file in responses/).
Documents: docs/<externalRef>.md. Research extracts: research/target-<tcin>.json.

## Attempts and fixes
| externalRef | Attempt | Result | Codes | Change made |
| --- | --- | --- | --- | --- |
| HP-SONY-WH1000XM5 | validate 1 | passed | SPECIFICATION_CONFLICT (W) row "Battery life" = "Up to 30 hours" vs attributes.battery_life_hours 30 | removed the row |
| HP-SONY-WH1000XM5 | validate 2 + submit | IN_REVIEW LSG2ZSFXDFYKN5 | - | - |
| COF-MRCOFFEE-12PROG | validate + submit | IN_REVIEW LSG2ZT92ZLH43M | - | - |
| COF-CUISINART-DCC3200 | validate + submit | IN_REVIEW LSG2ZT93LDL8N6 | - | - |
| KB-LOGI-MXKEYSS | validate + submit | IN_REVIEW LSG2ZTI7LUKYYP | - | (Target images were 900 px on gray; switched to Logitech CDN before first validation) |
| KB-LOGI-PEBBLE2 | validate + submit | IN_REVIEW LSG2ZTI8GNBWG2 | - | same as above |
| HP-SONY-WHCH520 | validate + submit | IN_REVIEW LSG2ZTNHDSD98H | - | - |
| HP-BOSE-QCULTRA | validate + submit | IN_REVIEW LSG2ZTNINKI9DT | - | - |
| HP-BEATS-SOLO4 | validate + submit | IN_REVIEW LSG2ZTNK5VSS1U | - | - |
| KB-RAZER-HUNTSMANMINI | validate + submit | IN_REVIEW LSG2ZTVXXQ6UWY | - | - |
| KB-RAZER-ORNATAV3X | validate 1 | failed | IMAGE_MAIN_BACKGROUND (E) images[0].url | keyboard touches the frame edge; requested the same photo with a 100 px white margin (scene7 extend/bgc) |
| KB-RAZER-ORNATAV3X | validate 2 + submit | IN_REVIEW LSG2ZTVXCAK83M | - | - |
| COF-HB-46290 | validate + submit | IN_REVIEW LSG2ZTZNSBBFUQ | - | - |
| COF-HB-PROG12-SS | validate 1 | passed | - | removed a gallery infographic before submitting |
| COF-HB-PROG12-SS | validate 2 + submit | IN_REVIEW LSG2ZTZOA7L91D | - | - |
| BLD-HB-58146 / BLD-OSTER-2IN1 / BLD-OSTER-EASYCLEAN | validate 1 | passed | SPECIFICATION_CONFLICT (W) row "Capacity" (e.g. "40 fl oz") vs attributes.capacity_oz | renamed row to "Jar capacity" |
| BLD-* (4) | validate + submit | IN_REVIEW LSG2ZU3LZLPZB6 / LSG2ZU3MLGC076 / LSG2ZU3N3P3B42 / LSG2ZU3NQ8OBGH | - | MAIN images for HB/Oster pre-padded with white margin after local check |
| FAN-* (4) | validate + submit | IN_REVIEW LSG2ZU8UTYVE9U / LSG2ZU8VUSVHTT / LSG2ZU8WFJJ56Q / LSG2ZU8X52HSEA | - | - |

All 20 submissions: status IN_REVIEW, revision 1, publishIntent true (publish: true). No VALIDATION_FAILED / REJECTED received yet (operator review pending).

## Probes (validate only, externalRef PROBE-*, nothing submitted)
- images: 300 px image -> IMAGE_TOO_SMALL; unresolvable host -> IMAGE_FETCH_FAILED (works as documented)
- quoted categoryId accepted; stale etag -> SPEC_VERSION_STALE (W)
- 8 Key Features bullets -> FIELD_TYPE (no dedicated code)
- "$19.99" -> CONTENT_PRICE_OR_PROMO with message 'Contains "$1"'
- only the first match per code per section is reported
- "BEST" in Title, "best", "guaranteed" not flagged; "number one" flagged
- re-submit same revision + same body (with or without the original key) -> returns existing submission; changed body -> LISTING_REVISION_CONFLICT; same key + changed body -> COMMON_IDEMPOTENCY_KEY_REUSED
- validate of an already-submitted revision -> REVISION_CONFLICT ERROR

## Self-initiated revisions (after review of own documents)
| externalRef | Revision | Result | Change |
| --- | --- | --- | --- |
| FAN-LASKO-3733 | 2 | IN_REVIEW LSG2ZUN5SCAQDE (rev 1 LSG2ZU8UTYVE9U -> SUPERSEDED) | removed "costs less than 2 cents per hour" (money figure) from Key Features and Description |
| BLD-OSTER-EASYCLEAN | 2 | IN_REVIEW LSG2ZUNULHZPC1 (rev 1 LSG2ZU3N3P3B42 -> SUPERSEDED) | removed color Gray (inferred from photo, not stated by source) |

Final sweep 14:32 UTC: 20 active submissions IN_REVIEW, 2 SUPERSEDED, none reviewed yet.
