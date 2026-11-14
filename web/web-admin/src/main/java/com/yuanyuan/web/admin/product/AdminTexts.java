package com.yuanyuan.web.admin.product;

import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.ShelfBlocker;
import com.yuanyuan.product.api.ValidationIssue;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * 商品上架前置条件、产品保存提示与批量上下架失败原因按请求语言出文案（管理后台中文，变更 iteration-5 #779）：
 * 有资源 key 的按 key 解析，没有的（扩展点给的原因）保留英文 message。买家与开放接口不经这里，仍是英文。
 */
@Component
class AdminTexts {

    private final ShopMessages messages;

    AdminTexts(ShopMessages messages) {
        this.messages = messages;
    }

    List<ShelfBlocker> blockers(List<ShelfBlocker> in) {
        if (in == null) {
            return List.of();
        }
        Locale l = ShopMessages.currentLocale();
        return in.stream()
                .map(b -> new ShelfBlocker(
                        b.code(), b.field(), text(b.messageKey(), b.args(), b.message(), l), b.messageKey(), b.args()))
                .toList();
    }

    List<ValidationIssue> issues(List<ValidationIssue> in) {
        if (in == null) {
            return List.of();
        }
        Locale l = ShopMessages.currentLocale();
        return in.stream()
                .map(i -> new ValidationIssue(
                        i.fieldPath(),
                        i.code(),
                        text(i.messageKey(), i.args(), i.message(), l),
                        i.messageKey(),
                        i.args()))
                .toList();
    }

    /** 批量结果的失败原因：逗号分隔的上架原因码或错误码，逐个转成文案，中文直接拼接、英文以空格分隔；认不出的原样保留。 */
    ProductAdminSupport.BatchResponse batch(BatchResult r) {
        Locale l = ShopMessages.currentLocale();
        Map<Long, String> failed = new LinkedHashMap<>();
        r.failed().forEach((id, codes) -> failed.put(id, reasons(codes, l)));
        return ProductAdminSupport.BatchResponse.of(new BatchResult(r.succeeded(), failed));
    }

    String reasons(String codes, Locale l) {
        if (codes == null || codes.isBlank()) {
            return codes;
        }
        return Arrays.stream(codes.split(","))
                .map(String::trim)
                .map(c -> {
                    String shelf = messages.find(ShelfBlocker.KEY_PREFIX + c, List.of(), l);
                    if (shelf != null) {
                        return shelf;
                    }
                    String error = messages.find(c, List.of(), l);
                    return error != null ? error : c;
                })
                .collect(Collectors.joining(l.getLanguage().equals("zh") ? "" : " "));
    }

    private String text(String key, List<String> args, String fallback, Locale l) {
        return key == null ? fallback : messages.text(key, args, fallback, l);
    }
}
