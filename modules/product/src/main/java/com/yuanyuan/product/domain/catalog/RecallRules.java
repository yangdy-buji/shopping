package com.yuanyuan.product.domain.catalog;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/** 召回单的入参规则（纯函数，变更 iteration-5 #64、#65）。 */
public final class RecallRules {

    public static final int TITLE_MAX = 200;
    public static final int HAZARD_MAX = 512;
    public static final int NOTICE_TEXT_MAX = 5000;
    public static final int NOTICE_URL_MAX = 512;
    public static final int CPSC_REF_MAX = 64;
    public static final int SCOPE_MAX = 200;

    private RecallRules() {}

    /** 去重、去空；productIds 与 offerIds 合计 1–200 个。 */
    public static List<Long> distinctIds(List<Long> ids) {
        if (ids == null) {
            return List.of();
        }
        return new ArrayList<>(
                new LinkedHashSet<>(ids.stream().filter(i -> i != null && i > 0).toList()));
    }

    public static void requireScope(List<Long> productIds, List<Long> offerIds) {
        int n = productIds.size() + offerIds.size();
        if (n == 0 || n > SCOPE_MAX) {
            throw invalid("product.recallScopeRequired");
        }
    }

    /** 标题、危害与公告正文必填且不超长；CPSC 编号与链接可空，链接只收 http / https。 */
    public static void requireText(String title, String hazard, String noticeText, String cpscRef, String noticeUrl) {
        if (blank(title)
                || blank(hazard)
                || blank(noticeText)
                || title.strip().length() > TITLE_MAX
                || hazard.strip().length() > HAZARD_MAX
                || noticeText.strip().length() > NOTICE_TEXT_MAX
                || (cpscRef != null && cpscRef.strip().length() > CPSC_REF_MAX)) {
            throw invalid("product.recallFieldsRequired");
        }
        if (!blank(noticeUrl)) {
            String u = noticeUrl.strip().toLowerCase(Locale.ROOT);
            if (noticeUrl.strip().length() > NOTICE_URL_MAX || !(u.startsWith("https://") || u.startsWith("http://"))) {
                throw invalid("product.recallNoticeUrl");
            }
        }
    }

    public static void requireRemedy(Object remedy) {
        if (remedy == null) {
            throw invalid("product.recallFieldsRequired");
        }
    }

    /** 召回单号：RC + 雪花 id 的 36 进制。 */
    public static String recallNo(long id) {
        return "RC" + Long.toString(id, 36).toUpperCase(Locale.ROOT);
    }

    public static String trimToNull(String s) {
        return blank(s) ? null : s.strip();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static BizException invalid(String key) {
        return new BizException(
                CommonError.COMMON_INVALID_ARGUMENT, MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, key));
    }
}
