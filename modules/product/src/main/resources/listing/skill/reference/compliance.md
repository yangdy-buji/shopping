# Compliance fields

Fill compliance only from the product label, the manufacturer's documents or the safety data sheet. Never guess, and never keep a value from a template or an example: templates leave these fields empty on purpose and example values are made up. When a category requires a field (the spec lists "Compliance required" and the template marks it REQUIRED), the document fails with COMPLIANCE_REQUIRED until you provide it.

Make the fields agree with the rest of the document: a product with a battery life, a charging port or "rechargeable" in its features has batteries, so `type: NONE` is wrong.

## California Proposition 65 (`compliance.prop65`)
- `required: false` only when you checked the package or the manufacturer's documents and they carry no Prop 65 warning. If you couldn't check, leave prop65 out (when the category requires it, tell the user what is missing).
- `required: true` needs `warningType` (CANCER, REPRO or BOTH) and `chemicals` (names as printed on the warning, e.g. "Lead").

## Hazardous materials (`compliance.hazmat`)
- `hazmat: NONE` for ordinary goods.
- Otherwise `{hazmatClass: CLASS_9, unNumber: UN3481}`; hazmatClass is one of LIMITED_QUANTITY, CLASS_1 … CLASS_9.
- Hazmat items can't ship to APO/FPO addresses: do not set `shipRestriction.noApoFpo: false` for them.

## Batteries (`compliance.batteries`)
- `type`: NONE (no battery at all), LITHIUM_ION, LITHIUM_METAL or ALKALINE. Most wireless headphones, keyboards and other cordless devices contain a lithium-ion battery.
- `packing`: IN_EQUIPMENT (built in; `contained: true` means the same), WITH_EQUIPMENT (packed with the device) or STANDALONE (spare batteries).
- `wattHours` for lithium-ion batteries when it is printed on the battery.
- Lithium-metal batteries, and lithium-ion batteries sold on their own (STANDALONE), must declare a hazmat class; otherwise you get SHIP_RESTRICTION_CONFLICT.

## Children's products (`compliance.children`)
- `isChildrenProduct: true` for products designed primarily for children 12 and under (CPSIA).
- Then `cpsiaCertNo` (the Children's Product Certificate number) and `minAgeMonths` are required.

## Shipping restrictions (`shipRestriction`)
- `blockedStates`: two-letter US state codes the item can't ship to.
- `noPoBox`, `noApoFpo`: true when the carrier or the product does not allow these addresses.

## Not accepted in this version
Age-restricted products, food and perishable goods can't be listed yet (PHASE1_CATEGORY_NOT_ALLOWED); `compliance.ageRestricted` is kept but not used.
