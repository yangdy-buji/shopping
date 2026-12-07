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
        // 超出上限的图片不再逐张检查：每张都会抓取外部地址，文档已因超限被拒，不能让一份文档触发上千次外呼
        int checked = Math.min(doc.images().size(), MAX_IMAGES);
        for (int i = 0; i < checked; i++) {
            hasMain |= image("images[" + i + "]", doc.images().get(i), skus);
        }
        if (!hasMain) {
            issues.field(IssueCode.FIELD_REQUIRED, "images", "At least one image must have role MAIN.", "role: MAIN");
        }
    }

    /** 检查一张图片的声明与内容；返回它是否为合法的 MAIN 图。url 与 uploadId 都没有时不再检查其他字段。 */
    private boolean image(String p, Image img, Set<String> skus) {
        if (img.url() == null && img.uploadId() == null) {
            issues.field(IssueCode.FIELD_REQUIRED, p + ".url", "Each image needs url or uploadId.", "url or uploadId");
            return false;
        }
        if (img.url() != null && img.uploadId() != null) {
            issues.field(IssueCode.FIELD_TYPE, p, "Use either url or uploadId, not both.", "url or uploadId");
        }
        boolean main = false;
        if (!missing(p + ".role", img.role())) {
            if (!IMAGE_ROLES.contains(img.role())) {
                enumError(p + ".role", img.role(), IMAGE_ROLES);
            } else {
                main = "MAIN".equals(img.role());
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
            return main;
        }
        inspect(img, p + (img.url() != null ? ".url" : ".uploadId"));
        return main;
    }

    /** 抓取并检查图片内容：可用性、尺寸（长边下限）、主图白底。 */
    private void inspect(Image img, String path) {
        ValidationLookups.ImageCheck check = lookups.inspectImage(img);
        if (!check.fetched()) {
            issues.field(
                    IssueCode.IMAGE_FETCH_FAILED,
                    path,
                    "The image can't be used: " + check.reason() + ".",
                    "a public JPEG or PNG");
            return;
        }
        if (Math.max(check.width(), check.height()) < MIN_IMAGE_SIDE) {
            issues.field(
                    IssueCode.IMAGE_TOO_SMALL,
                    path,
                    "The image is %dx%d pixels.".formatted(check.width(), check.height()),
                    "longer side >= " + MIN_IMAGE_SIDE + " pixels");
        }
        if ("MAIN".equals(img.role()) && check.whiteBorderPermille() < MIN_WHITE_PERMILLE) {
            mainBackground(check, path);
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
