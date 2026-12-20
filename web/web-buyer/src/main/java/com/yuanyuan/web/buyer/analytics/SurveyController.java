package com.yuanyuan.web.buyer.analytics;

import com.yuanyuan.analytics.api.SurveyApi;
import com.yuanyuan.analytics.api.SurveyApi.Answer;
import com.yuanyuan.analytics.api.SurveyApi.SurveyStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.BuyerOnly;
import com.yuanyuan.web.buyer.trade.BuyerIdempotency;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Locale;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 支付后自报来源问卷（平台 SPI 计划 K3；引流页「来源归因」5）：支付成功页以父单下第一个子单号查询与作答；一个父单只问一次，答案写到每个子单。
 * 他人订单 403（ANA_SURVEY_FORBIDDEN），已答过 409（ANA_SURVEY_ANSWERED），未支付或问卷关闭 409（ANA_SURVEY_UNAVAILABLE）。提交支持 Idempotency-Key。
 */
@Tag(name = "buyer-analytics")
@RestController
@BuyerOnly
@RequestMapping("/api/buyer/v1/orders/{orderNo}/source-survey")
class SurveyController {

    private final SurveyApi surveys;
    private final BuyerIdempotency idempotency;

    SurveyController(SurveyApi surveys, BuyerIdempotency idempotency) {
        this.surveys = surveys;
        this.idempotency = idempotency;
    }

    /**
     * @param show 应展示问卷（开关打开、本人订单、已支付、父单未答过）
     * @param answer 已答时的答案（含 SKIPPED）
     */
    record SourceSurveyResponse(boolean show, String parentOrderNo, String answer) {
        static SourceSurveyResponse of(SurveyStatus s) {
            return new SourceSurveyResponse(s.show(), s.parentOrderNo(), s.answer());
        }
    }

    /**
     * @param answer PINTEREST / INSTAGRAM / FACEBOOK / TIKTOK / GOOGLE / FRIEND / OTHER / SKIPPED
     * @param otherText 仅 OTHER，最多 200 字；含邮箱或电话时不保存
     */
    record SourceSurveyRequest(String answer, String otherText) {}

    @Operation(operationId = "sourceSurveyStatus", summary = "支付后来源问卷是否应展示（同一父单只问一次）")
    @GetMapping
    SourceSurveyResponse status(@PathVariable String orderNo, HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        return SourceSurveyResponse.of(surveys.status(orderNo, userId));
    }

    @Operation(
            operationId = "sourceSurveyAnswer",
            summary = "回答或跳过（SKIPPED）支付后来源问卷；答案写到父单下每个子单，再次提交 ANA_SURVEY_ANSWERED")
    @PostMapping
    SourceSurveyResponse answer(
            @PathVariable String orderNo,
            @RequestBody SourceSurveyRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            HttpServletRequest http) {
        long userId = Auth.buyer(http).accountId();
        Answer answer = parse(req == null ? null : req.answer());
        String other = req == null ? null : req.otherText();
        return idempotency.run(
                "buyer:" + userId,
                "analytics.source-survey:" + orderNo,
                idempotencyKey,
                req,
                SourceSurveyResponse.class,
                () -> SourceSurveyResponse.of(surveys.answer(orderNo, userId, answer, other)));
    }

    private static Answer parse(String v) {
        if (v == null || v.isBlank()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        try {
            return Answer.valueOf(v.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
    }
}
