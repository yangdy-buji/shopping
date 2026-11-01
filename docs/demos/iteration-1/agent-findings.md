# Findings: problems an external agent hits with the listing skill (running notes)

1. OpenAPI link dead: agent-skills.json `openapi` and SKILL.md "OpenAPI: /v3/api-docs/open" both return 404 (nginx HTML page).
2. MCP advertised in agent-skills.json (`mcp.url`), `available:false`; /mcp returns 404 HTML. OK-ish, but SKILL.md lists MCP tools first.
3. templates/README.md says "Each <categoryId>.md file here is the template of a commonly used category" - the zip contains no template files; SKILL.md mentions no template links.
4. `frontmatterJsonSchema` in the spec response is a JSON-encoded string, not a JSON object (double parsing needed).
5. Category search: default 10 results; query "fan" returns only 10 "E2E Fans xxx > Tower Fans" test categories, real leaf "Home > ... > Fans" is not shown. `limit` param works (limit=50) but is undocumented; query "Fans" works. E2E test categories are visible in production search.
6. categoryId is a 19-digit snowflake (e.g. 2116892519894749186) > 2^53. Search returns it as a string, spec `fields[].allowedValues` as string, but fields/type say integer and JSON schema has `"const": 2116892520465174530` (number). JS/JSON-number clients will corrupt it. Submission response returns categoryId as string.
7. compliance.batteries is "required" for Headphones/Keyboards in spec.fields, but the frontmatterJsonSchema has no required for compliance/batteries, so check_listing.py can't catch it.
8. examples/keyboard.md does not match the real keyboard spec: uses `layout` (real: `keyboard_layout`), `switch_type: Tactile` (not in enum Mechanical/Membrane/Scissor/Optical), `connectivity: [Bluetooth, USB-C]` as a list (real: single enum, no USB-C value), `categoryId: 1203`, `batteries.contained` (fields.md uses `packing`). With attributes `additionalProperties:false` the example would fail.
9. CHANGELOG 1.0.0 dated 2026-11-13 (future date).
10. fields.md / specMarkdown row for compliance.hazmat has type "NONE | object" with an unescaped pipe, breaking the Markdown table columns.
11. fields.md table omits `attributes` and `variants[].variantAttrs` entirely (only mentioned in prose).
12. Image `source` enum (MANUFACTURER, OWN_PHOTO, SUPPLIER_LICENSED, BRAND_PROVIDED) has no value for "public image from a retailer CDN", although SKILL.md step 4 says "use public image URLs".
13. Rule "Leave gtin out only for private-label items" gives no guidance for branded items whose GTIN can't be verified.
14. Connectivity enums lack common combos: no "Bluetooth and Wired" (e.g. Bluetooth headphones with 3.5 mm cable / Bluetooth keyboards with USB-C wired mode).
15. Prop 65: compliance.md says `required:false` "when the package or manufacturer does not carry a Prop 65 warning", but the template pre-fills `prop65: { required: false }` - an agent that keeps the template asserts a fact it never checked.
16. Specifications row "Battery life | Up to 30 hours" raised SPECIFICATION_CONFLICT against attributes.battery_life_hours=30: row names are fuzzy-matched to attribute codes (not documented: "Rows named like an attribute code") and values are compared as strings, so a semantically equal row warns.
17. Backend returned 502 Bad Gateway for ~30 s during the run (14:01 UTC) on public and authenticated endpoints.
18. Validator reports only the first match per issue code per section (e.g. price, then after the fix the next one) -> extra round trips; not documented.
19. CONTENT_PRICE_OR_PROMO message truncates the match: "$19.99" reported as 'Contains "$1"'.
20. Superlative / all-caps rules not enforced (isolated probes): Title "BEST Lasko ..." passed; bullet "The best desk fan ..." passed; bullet "2 POWERFUL QUIET speeds" passed. Flagged correctly: "number one", "guaranteed", "#1". Acronyms RGB/PBT/USB-C also pass (fine), so the all-caps check seems absent rather than acronym-aware.
21. Key Features bullet-count violation is reported as FIELD_TYPE ("Key Features has 8 bullet points") - not a type error; no dedicated code in issue-codes.md.
22. SPECIFICATION_CONFLICT matching is inconsistent: "Capacity" row matched capacity_oz (blenders) but not capacity_cups (coffee makers); "Battery life" matched battery_life_hours. Values compared literally ("40 fl oz" vs 40).
23. Validate (dry run) of an already-submitted externalRef+revision returns REVISION_CONFLICT ERROR, while SKILL/fields say "Reuse the same revision when retrying" and submit does accept the identical retry. Message "revision 1 is not the latest revision (1) + 1" is awkward.
24. /validate requires the API key (401 without) - the REST table does not say which endpoints need auth (only "Public, no token needed" list implies it).
26. Closed colour enum (11 values) forces lossy mapping (Smoky Pink->Pink, Graphite->Black/Gray, Deep Plum->Purple) and there is no free-text colour name field; two real colours mapping to the same enum value (MX Keys S Graphite vs Pale Gray both "gray") hit VARIANT_DUPLICATE (confirmed by probe: two variants with color Black -> VARIANT_DUPLICATE).
27. IMAGE_MAIN_BACKGROUND apparently checks the image border: a correct white-background packshot where the product touches the frame edge (common for keyboards) fails; message says "background is not pure white" which is misleading.
29. Required packageDimsIn/weightLb (package, not product): manufacturer pages almost never publish package dimensions; the skill gives no guidance on acceptable sources.
30. Templates for Headphones and Keyboards pre-fill `batteries: { type: NONE }` although batteries are a required compliance field and almost all products in these categories have batteries; the Headphones exampleMarkdown even combines `battery_life_hours: 10` with `batteries: { type: NONE }`. An agent that keeps template defaults declares a false compliance fact that the validator accepts.
31. Status SUPERSEDED is not documented: submitting revision 2 while revision 1 is IN_REVIEW is accepted and revision 1 becomes SUPERSEDED (SKILL.md only mentions IN_REVIEW/APPROVED/PUBLISHED/VALIDATION_FAILED/REJECTED and says withdraw is only possible while IN_REVIEW). The skill doesn't say whether to withdraw first or just resubmit.
32. Validator accepted a monetary running-cost claim ("costs less than 2 cents per hour to run") without CONTENT_PRICE_OR_PROMO.
