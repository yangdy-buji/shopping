package com.yuanyuan.web.admin.product;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.ShelfBlocker;
import com.yuanyuan.product.api.ValidationIssue;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.context.support.ResourceBundleMessageSource;

/** 上架原因、保存提示与批量失败原因按请求语言出文案（变更 iteration-5 #779）。 */
class AdminTextsTest {

    private static final Locale ZH = Locale.forLanguageTag("zh-CN");

    private final AdminTexts texts = new AdminTexts(new ShopMessages(source()));

    private static ResourceBundleMessageSource source() {
        ResourceBundleMessageSource s = new ResourceBundleMessageSource();
        s.setBasename("i18n/messages");
        s.setDefaultEncoding(StandardCharsets.UTF_8.name());
        s.setFallbackToSystemLocale(false);
        s.setAlwaysUseMessageFormat(true);
        return s;
    }

    @AfterEach
    void reset() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void blockersAndIssuesAreChineseForChineseRequests() {
        LocaleContextHolder.setLocale(ZH);
        List<ShelfBlocker> b = texts.blockers(List.of(
                new ShelfBlocker(
                        "NO_EFFECTIVE_PRICE", "price", "Set a price first.", "SHELF_BLOCKER.NO_EFFECTIVE_PRICE"),
                new ShelfBlocker("EXT_CHECK", null, "Custom check failed.")));
        assertThat(b).extracting(ShelfBlocker::message).containsExactly("还没有生效的售价，请先设价。", "Custom check failed.");
        assertThat(b.getFirst().code()).isEqualTo("NO_EFFECTIVE_PRICE");
        List<ValidationIssue> i = texts.issues(List.of(new ValidationIssue(
                "mainImage", "MAIN_IMAGE_MISSING", "Add a main image.", "PRODUCT_ISSUE.MAIN_IMAGE_MISSING", null)));
        assertThat(i.getFirst().message()).isEqualTo("请添加主图。");
    }

    @Test
    void englishRequestsKeepTheEnglishMessage() {
        LocaleContextHolder.setLocale(Locale.US);
        assertThat(texts.blockers(List.of(new ShelfBlocker(
                                "OUT_OF_STOCK", "stock", "No sellable stock.", "SHELF_BLOCKER.OUT_OF_STOCK")))
                        .getFirst()
                        .message())
                .isEqualTo("No sellable stock.");
    }

    @Test
    void batchFailureCodesBecomeReadableText() {
        LocaleContextHolder.setLocale(ZH);
        ProductAdminSupport.BatchResponse r = texts.batch(new BatchResult(
                List.of(1L),
                Map.of(2L, "NO_EFFECTIVE_PRICE,OUT_OF_STOCK", 3L, "PRODUCT_OFFER_NOT_FOUND", 4L, "WEIRD")));
        assertThat(r.failed()).containsEntry("2", "还没有生效的售价，请先设价。没有可售库存，请先入库。").containsEntry("4", "WEIRD");
        assertThat(r.failed().get("3")).doesNotContain("PRODUCT_OFFER_NOT_FOUND");
        assertThat(texts.reasons("OUT_OF_STOCK,NO_EFFECTIVE_PRICE", Locale.US))
                .isEqualTo("No sellable stock. Set a price first.");
    }
}
