package com.yuanyuan.web.b2b;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import java.util.Locale;
import java.util.Map;

/** 接口层的入参辅助；长度与格式由 b2b 领域校验，错误形状与它一致（details.field）。 */
final class B2bArguments {

    private B2bArguments() {}

    static BizException invalid(String field) {
        return new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "b2b.field", field),
                Map.of("field", field));
    }

    /** 按联系人计频的键；与邮箱不会相同（没有 @）。 */
    static String contactSubject(long contactId) {
        return "contact:" + contactId;
    }

    /** 按邮箱计频的键（与领域的规范化一致）；空白为 null。 */
    static String emailSubject(String email) {
        return email == null || email.isBlank() ? null : email.strip().toLowerCase(Locale.ROOT);
    }
}
