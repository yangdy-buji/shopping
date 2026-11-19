package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.api.AnalyticsError;
import com.yuanyuan.analytics.api.SurveyApi;
import com.yuanyuan.analytics.infrastructure.AnalyticsReportRepository;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.trade.api.OrderAttributionQueryApi;
import com.yuanyuan.trade.api.OrderAttributionQueryApi.OrderGroup;
import com.yuanyuan.trade.api.OrderAttributionQueryApi.SubOrder;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 支付后自报来源问卷（平台 SPI 计划 K3 步骤 1–2，待定 K3-2）：按父单问一次，答案写到父单下每个子单（主键 order_no 保证每单只答一次，
 * 并发重复提交撞主键同样返回 ANA_SURVEY_ANSWERED）。订单归属与支付状态经 trade :: api 的 {@link OrderAttributionQueryApi#groupOf} 读取。
 */
@Service
class SurveyService implements SurveyApi {

    static final String FLAG = "analytics.survey";
    static final int OTHER_MAX = 200;

    private final AnalyticsReportRepository repo;
    private final OrderAttributionQueryApi orders;
    private final FeatureFlags flags;
    private final Clock clock;

    SurveyService(AnalyticsReportRepository repo, OrderAttributionQueryApi orders, FeatureFlags flags, Clock clock) {
        this.repo = repo;
        this.orders = orders;
        this.flags = flags;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public SurveyStatus status(String orderNo, long userId) {
        OrderGroup g = owned(orderNo, userId);
        Optional<String> existing = repo.surveyAnswerOf(orderNos(g));
        boolean show = existing.isEmpty() && paid(g) && flags.isOn(FLAG);
        return new SurveyStatus(show, g.parentOrderNo(), existing.orElse(null));
    }

    @Override
    @Transactional
    public SurveyStatus answer(String orderNo, long userId, Answer answer, String otherText) {
        if (answer == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        OrderGroup g = owned(orderNo, userId);
        if (!flags.isOn(FLAG) || !paid(g)) {
            throw new BizException(AnalyticsError.ANA_SURVEY_UNAVAILABLE);
        }
        List<String> nos = orderNos(g);
        if (repo.surveyAnswerOf(nos).isPresent()) {
            throw new BizException(AnalyticsError.ANA_SURVEY_ANSWERED);
        }
        String text = answer == Answer.OTHER ? cleanOther(otherText) : null;
        var now = TouchpointService.utc(clock.instant());
        try {
            for (String no : nos) {
                repo.insertSurvey(no, g.parentOrderNo(), userId, answer.name(), text, now);
            }
        } catch (DuplicateKeyException e) {
            throw new BizException(AnalyticsError.ANA_SURVEY_ANSWERED);
        }
        return new SurveyStatus(false, g.parentOrderNo(), answer.name());
    }

    /** 他人订单与不存在的订单一样返回 ANA_SURVEY_FORBIDDEN（不泄露订单号是否存在）。 */
    private OrderGroup owned(String orderNo, long userId) {
        return orders.groupOf(orderNo)
                .filter(g -> g.userId() == userId && !g.orders().isEmpty())
                .orElseThrow(() -> new BizException(AnalyticsError.ANA_SURVEY_FORBIDDEN));
    }

    private static boolean paid(OrderGroup g) {
        return g.orders().stream().anyMatch(SubOrder::paid);
    }

    private static List<String> orderNos(OrderGroup g) {
        return g.orders().stream().map(SubOrder::orderNo).toList();
    }

    /** 其他来源的补充说明：去空白、截断到 200 个字符；含邮箱、电话、卡号（PiiMasker 能识别的）时整段丢弃。 */
    static String cleanOther(String raw) {
        if (raw == null) {
            return null;
        }
        String t = raw.strip();
        if (t.isEmpty()) {
            return null;
        }
        if (t.codePointCount(0, t.length()) > OTHER_MAX) {
            t = t.substring(0, t.offsetByCodePoints(0, OTHER_MAX));
        }
        return PiiMasker.scrub(t).equals(t) ? t : null;
    }
}
