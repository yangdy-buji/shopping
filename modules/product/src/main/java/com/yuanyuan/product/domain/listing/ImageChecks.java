package com.yuanyuan.product.domain.listing;

import static com.yuanyuan.product.domain.listing.ListingValidator.IMAGE_ROLES;
import static com.yuanyuan.product.domain.listing.ListingValidator.IMAGE_SOURCES;
import static com.yuanyuan.product.domain.listing.ListingValidator.MAX_IMAGES;
import static com.yuanyuan.product.domain.listing.ListingValidator.MIN_IMAGE_SIDE;
import static com.yuanyuan.product.domain.listing.ListingValidator.MIN_WHITE_PERMILLE;

import com.yuanyuan.product.api.ListingProtocolApi.IssueSeverity;
import com.yuanyuan.product.domain.listing.ListingDocument.Image;
import com.yuanyuan.product.domain.listing.ListingDocument.Variant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** listing-md/v1 图片校验：角色、来源、尺寸与主图白底（自 ListingValidator 拆分）。 */
final class ImageChecks extends ListingCheck {

    ImageChecks(ListingCheck context) {
        super(context);
    }

    void images(List<Variant> variants) {
        if (doc.images().isEmpty()) {
            if (!issues.has(IssueCode.FIELD_TYPE, "images")) {
                issues.field(
                        IssueCode.FIELD_REQUIRED,
                        "images",
                        "At least one image with role MAIN is required.",
                        "images: [{url, role: MAIN, source}]");
            }
            return;
        }
        if (doc.images().size() > MAX_IMAGES) {
            issues.field(IssueCode.FIELD_TYPE, "images", "At most " + MAX_IMAGES + " images.", "<= " + MAX_IMAGES);
        }
        Set<String> skus = new HashSet<>();
        variants.forEach(v -> {
            if (v.sellerSku() != null) {
                skus.add(v.sellerSku());
            }
        });
        boolean hasMain = false;
        for (int i = 0; i < doc.images().size(); i++) {
            Image img = doc.images().get(i);
            String p = "images[" + i + "]";
            if (img.url() == null && img.uploadId() == null) {
                issues.field(
                        IssueCode.FIELD_REQUIRED, p + ".url", "Each image needs url or uploadId.", "url or uploadId");
                continue;
            }
            if (img.url() != null && img.uploadId() != null) {
                issues.field(IssueCode.FIELD_TYPE, p, "Use either url or uploadId, not both.", "url or uploadId");
            }
            if (!missing(p + ".role", img.role())) {
                if (!IMAGE_ROLES.contains(img.role())) {
                    enumError(p + ".role", img.role(), IMAGE_ROLES);
                } else if ("MAIN".equals(img.role())) {
                    hasMain = true;
                }
            }
            if (img.source() == null) {
                issues.field(
                        IssueCode.IMAGE_SOURCE_MISSING,
                        p + ".source",
                        "The image source is not declared.",
                        String.join(" / ", IMAGE_SOURCES));
            } else if (!IMAGE_SOURCES.contains(img.source())) {
                enumError(p + ".source", img.source(), IMAGE_SOURCES);
            }
            for (String s : img.variantSkus()) {
                if (!skus.contains(s)) {
                    enumError(p + ".variantSkus", s, List.copyOf(skus));
                }
            }
            if (img.altText() != null && img.altText().length() > 255) {
                tooLong(p + ".altText", 255);
            }
            if (img.url() != null && !img.url().matches("(?i)https?://\\S+")) {
                issues.field(IssueCode.FIELD_TYPE, p + ".url", "Image url must be an http(s) URL.", "https://…");
                continue;
            }
            ValidationLookups.ImageCheck check = lookups.inspectImage(img);
            if (!check.fetched()) {
                issues.field(
                        IssueCode.IMAGE_FETCH_FAILED,
                        p + (img.url() != null ? ".url" : ".uploadId"),
                        "The image can't be used: " + check.reason() + ".",
                        "a public JPEG or PNG");
                continue;
            }
            if (Math.max(check.width(), check.height()) < MIN_IMAGE_SIDE) {
                issues.field(
                        IssueCode.IMAGE_TOO_SMALL,
                        p + (img.url() != null ? ".url" : ".uploadId"),
                        "The image is " + check.width() + "x" + check.height() + " pixels.",
                        "longer side >= " + MIN_IMAGE_SIDE + " pixels");
            }
            if ("MAIN".equals(img.role()) && check.whiteBorderPermille() < MIN_WHITE_PERMILLE) {
                mainBackground(check, p + (img.url() != null ? ".url" : ".uploadId"));
            }
        }
        if (!hasMain) {
            issues.field(IssueCode.FIELD_REQUIRED, "images", "At least one image must have role MAIN.", "role: MAIN");
        }
    }

    /**
     * 主图白底：四角不白 = 背景不是纯白（ERROR）；四角是白的但边缘白色比例不足 = 主体贴边或边距不足（WARNING：设计只要求白底，
     * 贴边的白底产品图不拦，但提示留白边）。
     */
    void mainBackground(ValidationLookups.ImageCheck check, String path) {
        int whitePercent = check.whiteBorderPermille() / 10;
        if (!check.whiteBackground()) {
            issues.field(
                    IssueCode.IMAGE_MAIN_BACKGROUND,
                    path,
                    "The MAIN image background is not pure white: the corners are not white and only " + whitePercent
                            + "% of the outer border is white.",
                    "a pure white background (RGB 255,255,255) around the product");
        } else {
            issues.field(
                    IssueCode.IMAGE_MAIN_BACKGROUND,
                    IssueSeverity.WARNING,
                    path,
                    "The MAIN image background is white, but the product touches or nearly touches the edge of the"
                            + " frame (only " + whitePercent + "% of the outer 3% border is white).",
                    "a white margin of at least 3% of the width and height on every side");
        }
    }
}
