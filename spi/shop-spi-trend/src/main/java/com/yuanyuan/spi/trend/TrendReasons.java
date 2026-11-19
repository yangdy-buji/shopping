package com.yuanyuan.spi.trend;

/** 热度来源契约的原因码（{@code SpiException.invalidRequest(原因码, 消息)}）。 */
public final class TrendReasons {

    /** 声明与端口不一致（{@link TrendProfileValidator}）。 */
    public static final String PROFILE_INCONSISTENT = "PROFILE_INCONSISTENT";

    /** 验证请求的关键词超过来源声明的单次上限。 */
    public static final String TOO_MANY_KEYWORDS = "TOO_MANY_KEYWORDS";

    /** 导入载荷无法解析（类型不支持、格式错误）。 */
    public static final String INBOUND_INVALID = "INBOUND_INVALID";

    private TrendReasons() {}
}
