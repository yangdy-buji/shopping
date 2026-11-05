package com.yuanyuan.product.domain.listing;

import static com.yuanyuan.product.domain.listing.ListingValidator.MAX_FEATURES;
import static com.yuanyuan.product.domain.listing.ListingValidator.MIN_FEATURES;
import static com.yuanyuan.product.domain.listing.ListingValidator.TITLE_MAX;

import com.yuanyuan.product.api.ListingProtocolApi.IssueSeverity;
import com.yuanyuan.product.domain.listing.ListingDocument.SpecRow;
import java.util.List;

/** listing-md/v1 正文校验：标题、卖点、描述等段落的长度与内容规则（自 ListingValidator 拆分）。 */
final class BodyChecks extends ListingCheck {

    BodyChecks(ListingCheck context) {
        super(context);
    }

    void body() {
        String title = doc.title();
        if (title != null) {
            if (title.isBlank()) {
                issues.section(IssueCode.FIELD_REQUIRED, "Title", null, "Title is empty.", "one line of plain text");
            } else if (title.length() > TITLE_MAX) {
                issues.section(
                        IssueCode.FIELD_TYPE,
                        "Title",
                        null,
                        "Title is " + title.length() + " characters.",
                        "<= " + TITLE_MAX + " characters");
            }
        }
        if (doc.keyFeatures().isEmpty() && sectionPresent("Key Features")) {
            issues.section(
                    IssueCode.FIELD_REQUIRED, "Key Features", null, "Key Features is empty.", "3-7 bullet points");
        } else if (sectionPresent("Key Features")
                && (doc.keyFeatures().size() < MIN_FEATURES || doc.keyFeatures().size() > MAX_FEATURES)) {
            issues.section(
                    IssueCode.FIELD_TYPE,
                    "Key Features",
                    null,
                    "Key Features has " + doc.keyFeatures().size() + " bullet points.",
                    MIN_FEATURES + "-" + MAX_FEATURES + " bullet points");
        }
        if (doc.description() != null && doc.description().isBlank()) {
            issues.section(
                    IssueCode.FIELD_REQUIRED, "Description", null, "Description is empty.", "paragraphs or lists");
        }
        // 正文逐行检查（每处命中一条 Issue，行号为原文行号）；标题与卖点另查全大写单词（WARNING）
        sectionLines("Title", true);
        sectionLines("Key Features", true);
        sectionLines("Description", false);
        for (SpecRow row : doc.specifications()) {
            content("Specifications", row.line(), row.name() + " " + row.value());
        }
        sectionLines("In the Box", false);
        if (sectionPresent("Sources") && doc.sources().isEmpty()) {
            issues.section(
                    IssueCode.FIELD_REQUIRED,
                    "Sources",
                    null,
                    "List the sources of the information.",
                    "URLs or uploadIds, one per line");
        }
    }

    /** 章节标题之后、下一个二级标题之前的每个非空行。 */
    void sectionLines(String section, boolean checkCaps) {
        Integer heading = parsedSectionLine(section);
        if (heading == null) {
            return;
        }
        for (int i = heading; i < rawLines.size(); i++) {
            String l = rawLines.get(i);
            if (l.matches("##(\\s.*)?")) {
                break;
            }
            if (l.isBlank()) {
                continue;
            }
            content(section, i + 1, l);
            if (checkCaps) {
                for (ContentRules.Hit h : lookups.contentRules().allCaps(l, doc.brand())) {
                    issues.section(
                            h.code(),
                            IssueSeverity.WARNING,
                            section,
                            i + 1,
                            "Avoid all-caps words such as \"" + h.matched() + "\".",
                            "Title Case or sentence case; acronyms such as USB or HDMI are fine");
                }
            }
        }
    }

    void content(String section, Integer line, String text) {
        List<ContentRules.Hit> markup = ContentRules.html(text);
        if (markup.isEmpty()) {
            markup = ContentRules.link(text);
        }
        report(section, line, markup, "plain Markdown without HTML or links");
        report(
                section,
                line,
                lookups.contentRules().priceOrPromo(text),
                "no price, money amount, discount or promotion");
        report(
                section,
                line,
                lookups.contentRules().healthClaim(text),
                "no disease or medical claims, no unverified certifications");
        report(
                section,
                line,
                lookups.contentRules().prohibited(text),
                "factual wording without superlatives, rankings or guarantees");
    }

    void report(String section, Integer line, List<ContentRules.Hit> hits, String expected) {
        for (ContentRules.Hit h : hits) {
            issues.section(h.code(), section, line, "Contains \"" + abbreviate(h.matched()) + "\".", expected);
        }
    }
}
