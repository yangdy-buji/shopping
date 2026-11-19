package com.yuanyuan.agent.api;

import java.util.List;

/**
 * 内容红线检查器（平台 SPI 计划 G1，platform-spi #700–#719）：供应链入库文案、选品上架文案与引流帖子共用一套规则——
 * 词规则读 product 合规规则库（违禁词、功效宣称，与新增的内容红线类 CONTENT_REDLINE），红线类别：无法证实的功效、产地声明（Made in USA 等）、
 * 认证声明、虚假紧迫感、伪造评价或顾客人设、冒充网红或其他品牌。AI 生成的文案在输出后必须再过一遍。
 *
 * <p>开关 {@code agent.content-guard} 关闭时只跑违禁词与功效宣称（与发品一致），不跑内容红线。价格与当前售价一致、引用商品在售有货由 G2 检查。
 * 纯文本检查，无副作用，不调用 AI。
 */
public interface ContentGuardApi {

    /** 单次检查的最大字符数（超过为 AGT_CONTENT_INVALID）。 */
    int MAX_TEXT = 20_000;

    ContentCheckResult check(ContentCheckRequest request);

    /**
     * @param usage 文案用途（可空；预留给按用途区分的规则）
     * @param productIds 引用的商品（可空；预留给 G2 的价格与库存检查）
     * @param locale 语言（可空，缺省 en；只影响调用方展示，判定不分语言）
     */
    record ContentCheckRequest(String text, LicenseScope usage, List<Long> productIds, String locale) {}

    /**
     * @param redLinesApplied 本次是否跑了内容红线（开关 agent.content-guard）
     * @param ruleVersion 合规规则库生效版本（0 为内置规则）
     */
    record ContentCheckResult(boolean passed, List<Violation> violations, boolean redLinesApplied, int ruleVersion) {}

    /**
     * @param code PROHIBITED_WORD / HEALTH_CLAIM / UNPROVEN_EFFICACY / ORIGIN_CLAIM / CERT_CLAIM / FAKE_URGENCY / FAKE_REVIEW /
     *     IMPERSONATION / CONTENT_REDLINE（运营新增、规则号不带已知类别）
     * @param ruleCode 命中的规则号（规则库或内置）
     * @param start 在原文里的下标（含），end 不含；前端据此高亮
     * @param messageKey 资源 key {@code AGT_CONTENT.<code>}（中英文），说明为什么不行
     */
    record Violation(String code, String ruleCode, String matched, int start, int end, String messageKey) {}
}
