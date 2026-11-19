package com.yuanyuan.analytics.api;

/**
 * 支付后自报来源问卷（引流页「来源归因」5；平台 SPI 计划 K3）：支付成功页可跳过的单选题“你从哪里知道我们的？”。
 * 一个父单只问一次：以父单下任一子单号作答，答案写到父单下每个子单（同一答案多行，报表按子单计数）；跳过记 {@code SKIPPED}，之后不再问。
 * 开关 {@code analytics.survey} 关闭时不展示、不接受提交。
 */
public interface SurveyApi {

    /** 允许的答案。 */
    enum Answer {
        PINTEREST,
        INSTAGRAM,
        FACEBOOK,
        TIKTOK,
        GOOGLE,
        FRIEND,
        OTHER,
        SKIPPED
    }

    /**
     * 是否应展示问卷：开关打开、订单本人、父单下子单都已支付且未答过。
     * 订单不是本人的（含不存在）抛 {@link AnalyticsError#ANA_SURVEY_FORBIDDEN}。
     */
    SurveyStatus status(String orderNo, long userId);

    /**
     * 作答或跳过（{@link Answer#SKIPPED}）。他人订单 ANA_SURVEY_FORBIDDEN；未支付或开关关闭 ANA_SURVEY_UNAVAILABLE；
     * 已答过（含并发重复提交）ANA_SURVEY_ANSWERED。{@code otherText} 只在 OTHER 时保存，去空白截断到 200 字，含邮箱或电话时丢弃。
     */
    SurveyStatus answer(String orderNo, long userId, Answer answer, String otherText);

    /**
     * @param show 应展示问卷
     * @param answer 已答时的答案（含 SKIPPED），未答为空
     */
    record SurveyStatus(boolean show, String parentOrderNo, String answer) {}
}
