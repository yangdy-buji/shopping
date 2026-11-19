package com.yuanyuan.product.api;

import java.util.List;
import java.util.Set;

/**
 * 按合规规则库当前生效版本扫描任意文本（平台 SPI 计划 G1，platform-spi #700）：agent 的内容红线检查器经此复用发品的同一套词规则，
 * 不另建词库。只读，不开案件、不影响发品校验与巡检。读不到已发布版本时退回内置规则（同发品校验）。
 */
public interface ContentRuleScanApi {

    /** 规则类别（{@link ComplianceRulesApi.WordRule#kind()}）。 */
    String PROHIBITED = "PROHIBITED";

    String HEALTH_PHRASE = "HEALTH_PHRASE";

    /** 含此类别时按「同一句里功效动词 + 疾病词」判定功效宣称（DISEASE 单独不记）。 */
    String HEALTH_VERB = "HEALTH_VERB";

    /** 内容红线（引流帖子与上架文案专用，发品校验与巡检不读）；规则号 {@code redline.<类别>.<名>}。 */
    String CONTENT_REDLINE = "CONTENT_REDLINE";

    /**
     * @param kinds 要扫描的类别；空集合返回空表
     * @return 按规则顺序的全部命中，[start, end) 为在 text 里的下标
     */
    List<TextHit> scan(String text, Set<String> kinds);

    /** 当前生效的规则里有没有这一类规则（例如运营发布的新版本删掉了全部 CONTENT_REDLINE 时为 false，调用方用内置兜底）。 */
    boolean defines(String kind);

    /** 当前生效的规则版本号（0 表示内置规则）。 */
    int ruleVersion();

    record TextHit(String ruleCode, String kind, String matched, int start, int end) {}
}
