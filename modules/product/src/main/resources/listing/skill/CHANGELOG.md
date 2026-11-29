# Changelog — listing-publisher

## 1.7.0 — 2026-11-28
- Unknown keys inside objects (variants, images, compliance and its parts, shipRestriction, netContent, offer, offer.returnPolicy, serviceOptions) are reported as a FIELD_TYPE WARNING at their path, like unknown top-level fields. They were silently ignored before, so a field written in the wrong place (for example `serviceOptions` under `offer`) looked accepted. Free-form maps (attributes, variantAttrs, offer.fulfillmentConfig) are not checked.
- `offer.returnPolicy` is required when the category has no default return policy: the spec marks it required (fields, JSON Schema, template and example) and validation reports FIELD_REQUIRED on `offer.returnPolicy`. Before, such a document passed validation and was then refused on submit with a plain 400. The spec ETag of those categories changes; categories with a default keep their ETag.

## 1.6.0 — 2026-11-04
- Content rules (prohibited words, price and promotion wording, health claims, words allowed in all caps) now live in a versioned rule library the platform can update. The first version is identical to the previous built-in rules, so results don't change today. The local `check_listing.py` is a fast first pass; `validate_listing` is always the authority.
- A rule update can add required compliance warnings to a category. They show up as required fields in that category's spec and as COMPLIANCE_REQUIRED from the validator, so fetch the spec again when its ETag changes.
- Items already on sale are inspected against the current rules. A hit can lead to the offer being taken down; update the listing and submit a new revision to fix it.

## 1.5.0 — 2026-11-04
- `serviceOptions` now takes effect: when the list is present it replaces the services attached to every offer in the document (`[]` removes them); when it is omitted, existing services stay as they are. Validation reports a `serviceOfferId` that is not one of your service offers (ENUM_NOT_ALLOWED), a repeated id (FIELD_TYPE), and services on anything other than a physical item delivered by the platform (ENUM_NOT_ALLOWED on `serviceOptions`). Changes apply immediately, like other offer settings.
- Each published version is now an immutable directory: `/skills/listing/<version>/` never changes, `v1` and `latest` move only when a new version is released.

## 1.4.0 — 2026-11-04
- Vouchers and digital codes: `offer.fulfillmentConfig` (object) is accepted for `fulfillmentType: VOUCHER` — `{totalUses, validDays | validTo, allStores | storeIds, maxUsesPerRedemption, refundPolicy}` — and `CREDENTIAL` — `{source: POOL, lowStockThreshold, autoCompleteDays}`. It is checked with the same rules as the admin form (FIELD_REQUIRED / FIELD_TYPE on `offer.fulfillmentConfig.*`) and ignored for PHYSICAL. Codes for CREDENTIAL items are imported by the merchant in the admin "code pool", not through the listing.

## 1.3.0 — 2026-11-03
- MCP server at `/mcp` (Streamable HTTP, API key in `Authorization: Bearer`): tools search_categories, get_listing_spec, validate_listing, submit_listing, get_listing_status, list_listing_submissions, withdraw_listing and upload_listing_image. Same validator, scopes and rate limits as the REST endpoints.
- agent-skills.json lists the MCP server as available; llms.txt links it.

## 1.2.0 — 2026-11-03
- Image uploads: `POST /open/listing/v1/uploads` returns a presigned PUT URL and an uploadId (JPEG, PNG or WebP, max 10 MB, 15 minutes); reference it as `images[].uploadId`. Uploaded images are checked like URL images and stored on the platform when the submission passes.

## 1.1.0 — 2026-11-01
- Templates no longer pre-fill compliance facts: required compliance fields are left empty with a REQUIRED comment, optional ones are commented out.
- Examples are generated from the live category spec (examples/<categoryId>.md, fictional values that pass the validator); the static keyboard example that didn't match the real spec was removed. templates/README.md lists the bundled files.
- Ids (categoryId, offerId, warrantyTermsId, freightTemplateId, serviceOfferId) are documented and typed as quoted strings in fields.md and the JSON Schema; unquoted numbers are still accepted.
- The spec response adds `frontmatterSchema` (JSON object); `frontmatterJsonSchema` (string) is deprecated. Category schemas list required compliance fields, required attributes and netContent, so check_listing.py finds them locally; check_listing.py also accepts a saved spec response and flags left-over placeholders.
- Validator: superlatives such as "best" are reported; all-caps words are checked in Title and Key Features (4+ letters); every occurrence is reported with its own line; money amounts are reported in full ("$19.99", "2 cents"); IMAGE_MAIN_BACKGROUND tells a non-white background (ERROR) apart from a product touching the frame edge (WARNING); Specifications rows match attributes by normalized name and compare number + unit; validating an already-submitted revision with the same content only warns (it is a retry).
- Docs: REST table shows auth and scopes; SUPERSEDED and "submit revision + 1 without withdrawing"; GTIN, package-dimension and image-source guidance; category search `limit` (max 50) and relevance order; OpenAPI at /v3/api-docs/open.

## 1.0.0 — 2026-11-01
- First release of the listing skill for listing-md/v1.
- REST endpoints for spec, category search, validate, submit, status, list and withdraw.
- Reference: field dictionary, issue codes, compliance notes, front-matter JSON Schema; local check script.
- Image uploads (uploadId) and the MCP server are not available yet: use public image URLs and the REST endpoints.
