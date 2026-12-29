package com.yuanyuan.web.seller;

import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.ShelfBlocker;
import com.yuanyuan.product.api.ValidationIssue;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** 上架条件、保存提示与批量失败原因按请求语言出文案。 */
@Component
class SellerTexts {

    private final ShopMessages messages;

    SellerTexts(ShopMessages messages) {
        this.messages = messages;
    }

    record SellerOfferIssueJson(String code, String field, String message) {}

    record SellerBatchFailureJson(String offerId, String reason) {}

    record SellerBatchJson(List<String> succeeded, List<SellerBatchFailureJson> failed) {}

    List<SellerOfferIssueJson> blockers(List<ShelfBlocker> in) {
        return in == null
                ? List.of()
                : in.stream()
                        .map(b -> new SellerOfferIssueJson(
                                b.code(), b.field(), text(b.messageKey(), b.args(), b.message())))
                        .toList();
    }

    List<SellerOfferIssueJson> issues(List<ValidationIssue> in) {
        return in == null
                ? List.of()
                : in.stream()
                        .map(i -> new SellerOfferIssueJson(
                                i.code(), i.fieldPath(), text(i.messageKey(), i.args(), i.message())))
                        .toList();
    }

    SellerBatchJson batch(BatchResult r) {
        return new SellerBatchJson(
                r.succeeded().stream().map(String::valueOf).toList(),
                r.failed().entrySet().stream()
                        .map(e -> new SellerBatchFailureJson(String.valueOf(e.getKey()), reasons(e.getValue())))
                        .toList());
    }

    /** 逗号分隔的原因码或错误码；认不出的原样保留。 */
    private String reasons(String codes) {
        if (codes == null || codes.isBlank()) {
            return codes;
        }
        Locale l = ShopMessages.currentLocale();
        return Arrays.stream(codes.split(","))
                .map(String::strip)
                .map(c -> {
                    String shelf = messages.find(ShelfBlocker.KEY_PREFIX + c, List.of(), l);
                    String found = shelf != null ? shelf : messages.find(c, List.of(), l);
                    return found != null ? found : c;
                })
                .collect(Collectors.joining("zh".equals(l.getLanguage()) ? "" : " "));
    }

    private String text(String key, List<String> args, String fallback) {
        return key == null ? fallback : messages.text(key, args, fallback, ShopMessages.currentLocale());
    }
}
