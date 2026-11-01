---
specVersion: listing-md/v1
categorySpecEtag: "c1203-0000"
externalRef: ACME-K1
revision: 1
categoryId: 1203
brand: Acme
modelNumber: K1-2026
variants:
  - sellerSku: ACME-K1-BLK
    gtin: "00812345678901"
    variantAttrs: { color: Black }
    weightLb: 1.16
    packageDimsIn: [17.5, 6.2, 2.1]
    handlingDays: 1
  - sellerSku: ACME-K1-WHT
    gtin: "00812345678918"
    variantAttrs: { color: White }
    weightLb: 1.16
    packageDimsIn: [17.5, 6.2, 2.1]
attributes:
  connectivity: [Bluetooth, USB-C]
  switch_type: Tactile
  layout: Full-size
images:
  - url: https://acme.example.com/k1/black-front.jpg
    role: MAIN
    variantSkus: [ACME-K1-BLK]
    altText: Acme K1 keyboard in black, front view
    source: MANUFACTURER
  - url: https://acme.example.com/k1/white-front.jpg
    role: GALLERY
    variantSkus: [ACME-K1-WHT]
    altText: Acme K1 keyboard in white, front view
    source: MANUFACTURER
compliance:
  prop65: { required: false }
  batteries: { type: LITHIUM_ION, contained: true, wattHours: 7.4 }
  hazmat: NONE
  children: { isChildrenProduct: false }
offer:
  itemCondition: NEW
  fulfillmentType: PHYSICAL
  deliveryModes: [PLATFORM]
publish: false
---
## Title
Acme K1 Wireless Mechanical Keyboard, Tactile Switches, Bluetooth and USB-C

## Key Features
- Connects to up to 3 devices over Bluetooth or USB-C
- Full-size layout with dedicated media keys
- Rechargeable battery, charges over USB-C

## Description
The Acme K1 is a full-size wireless mechanical keyboard for home and office.

Tactile switches give clear feedback on every key press.

## Specifications
| Name | Value |
| --- | --- |
| Battery | Built-in rechargeable lithium-ion |
| Cable | USB-C to USB-A, 5 ft |

## In the Box
- Keyboard
- USB-C cable

## Sources
- https://acme.example.com/products/k1 (variants, attributes, specifications)
- Package label photo (gtin, batteries)
