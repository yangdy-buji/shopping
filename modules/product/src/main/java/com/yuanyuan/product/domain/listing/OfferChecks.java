package com.yuanyuan.product.domain.listing;

import static com.yuanyuan.product.domain.listing.ListingValidator.CONDITIONS;
import static com.yuanyuan.product.domain.listing.ListingValidator.DELIVERY_MODES;
import static com.yuanyuan.product.domain.listing.ListingValidator.FULFILLMENT_TYPES;
import static com.yuanyuan.product.domain.listing.ListingValidator.SERVICE_MODES;

import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.product.domain.listing.ListingDocument.Offer;
import java.util.ArrayList;
import java.util.List;

/** listing-md/v1 offer 与服务选项校验（自 ListingValidator 拆分）。 */
final class OfferChecks extends ListingCheck {

    OfferChecks(ListingCheck context) {
        super(context);
    }

    Offer offer() {
        Offer o = doc.offer();
        if (o == null) {
            if (!issues.has(IssueCode.FIELD_TYPE, "offer")) {
                issues.field(
                        IssueCode.FIELD_REQUIRED,
                        "offer",
                        "The offer section is required.",
                        "offer: {itemCondition, fulfillmentType, deliveryModes, ...}");
            }
            return null;
        }
        String condition = o.itemCondition() == null ? "NEW" : o.itemCondition();
        if (!CONDITIONS.contains(condition)) {
            enumError("offer.itemCondition", condition, CONDITIONS);
        }
        String fulfillmentType = o.fulfillmentType();
        if (!missing("offer.fulfillmentType", o.fulfillmentType())) {
            fulfillmentType =
                    FulfillmentType.parse(o.fulfillmentType()).map(Enum::name).orElse(o.fulfillmentType());
            if (!FULFILLMENT_TYPES.contains(fulfillmentType)) {
                enumError("offer.fulfillmentType", o.fulfillmentType(), FULFILLMENT_TYPES);
            }
        }
        List<String> deliveryModes = new ArrayList<>();
        for (String m : o.deliveryModes()) {
            String mode = DeliveryBy.parse(m).map(Enum::name).orElse(m);
            if (!DELIVERY_MODES.contains(mode)) {
                enumError("offer.deliveryModes", m, DELIVERY_MODES);
            }
            deliveryModes.add(mode);
        }
        if (o.warrantyTermsId() != null && !lookups.warrantyTermsUsable(o.warrantyTermsId())) {
            issues.field(
                    IssueCode.ENUM_NOT_ALLOWED,
                    "offer.warrantyTermsId",
                    "Warranty terms " + o.warrantyTermsId() + " don't exist for this merchant.",
                    "an active warrantyTermsId of the shop");
        }
        var rp = o.returnPolicy();
        if (rp != null) {
            if (rp.returnable() == null) {
                issues.field(IssueCode.FIELD_REQUIRED, "offer.returnPolicy.returnable", null, "true or false");
            } else if (rp.returnable()) {
                if (rp.returnDays() == null) {
                    issues.field(IssueCode.FIELD_REQUIRED, "offer.returnPolicy.returnDays", null, "integer 1-365");
                } else if (rp.returnDays() < 1 || rp.returnDays() > 365) {
                    issues.field(
                            IssueCode.FIELD_TYPE,
                            "offer.returnPolicy.returnDays",
                            "returnDays must be 1-365.",
                            "1-365");
                }
            }
        }
        if (o.titleSuffix() != null) {
            if (o.titleSuffix().length() > 128) {
                tooLong("offer.titleSuffix", 128);
            }
            ContentRules.priceOrPromo(o.titleSuffix())
                    .forEach(h -> issues.field(
                            h.code(),
                            "offer.titleSuffix",
                            "titleSuffix contains \"" + h.matched() + "\".",
                            "no price or promotion"));
        }
        return new Offer(
                condition,
                fulfillmentType,
                deliveryModes,
                o.freightTemplateId(),
                o.warrantyTermsId(),
                o.returnPolicy(),
                o.titleSuffix());
    }

    void serviceOptions() {
        for (int i = 0; i < doc.serviceOptions().size(); i++) {
            var s = doc.serviceOptions().get(i);
            String p = "serviceOptions[" + i + "]";
            missing(p + ".serviceOfferId", s.serviceOfferId());
            if (!missing(p + ".mode", s.mode()) && !SERVICE_MODES.contains(s.mode())) {
                enumError(p + ".mode", s.mode(), SERVICE_MODES);
            }
        }
    }
}
