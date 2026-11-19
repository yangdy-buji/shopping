package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.ContentGuardApi;
import com.yuanyuan.agent.domain.ContentRedLines;
import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.ContentRuleScanApi;
import com.yuanyuan.product.api.ContentRuleScanApi.TextHit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

/**
 * {@link ContentGuardApi} 的实现（平台 SPI 计划 G1）：原文先逐字符归一化（{@link ContentRedLines#normalize}，长度不变），再交给 product 合规规则库扫描
 * （违禁词 PROHIBITED、功效宣称 HEALTH_PHRASE / 动词 + 疾病词，开关 agent.content-guard 打开时加 CONTENT_REDLINE）；规则库当前版本没有
 * CONTENT_REDLINE 类时用 {@link ContentRedLines} 内置规则兜底。不用 PRICE 类（帖子写价格、包邮是正常的，价格一致性由 G2 查）与全大写规则。
 * 同一位置被多条规则命中时只报一条（红线类优先于通用违禁词与功效宣称，说明更具体）。
 */
@Service
class ContentGuardService implements ContentGuardApi {

    private static final Set<String> WORD_KINDS =
            Set.of(ContentRuleScanApi.PROHIBITED, ContentRuleScanApi.HEALTH_PHRASE, ContentRuleScanApi.HEALTH_VERB);

    private final ContentRuleScanApi rules;
    private final AssetSettings settings;

    ContentGuardService(ContentRuleScanApi rules, AssetSettings settings) {
        this.rules = rules;
        this.settings = settings;
    }

    @Override
    public ContentCheckResult check(ContentCheckRequest request) {
        String text = request == null ? null : request.text();
        if (text == null || text.isBlank() || text.length() > MAX_TEXT) {
            throw new BizException(AgentError.AGT_CONTENT_INVALID);
        }
        boolean redLines = settings.contentGuardEnabled();
        String normalized = ContentRedLines.normalize(text);
        Set<String> kinds = new HashSet<>(WORD_KINDS);
        boolean fromRuleBook = redLines && rules.defines(ContentRuleScanApi.CONTENT_REDLINE);
        if (fromRuleBook) {
            kinds.add(ContentRuleScanApi.CONTENT_REDLINE);
        }
        List<Violation> found = new ArrayList<>();
        for (TextHit h : rules.scan(normalized, kinds)) {
            String code = switch (h.kind()) {
                case ContentRuleScanApi.PROHIBITED -> ContentRedLines.PROHIBITED_WORD;
                case ContentRuleScanApi.CONTENT_REDLINE -> ContentRedLines.violationOf(h.ruleCode());
                default -> ContentRedLines.HEALTH_CLAIM;
            };
            String matched =
                    ContentRuleScanApi.HEALTH_VERB.equals(h.kind()) ? h.matched() : text.substring(h.start(), h.end());
            found.add(new Violation(code, h.ruleCode(), matched, h.start(), h.end(), ContentRedLines.messageKey(code)));
        }
        if (redLines && !fromRuleBook) {
            for (ContentRedLines.Hit h : ContentRedLines.check(text)) {
                found.add(new Violation(
                        h.violationCode(),
                        h.ruleCode(),
                        h.matched(),
                        h.start(),
                        h.end(),
                        ContentRedLines.messageKey(h.violationCode())));
            }
        }
        List<Violation> violations = dedupe(found);
        return new ContentCheckResult(violations.isEmpty(), violations, redLines, rules.ruleVersion());
    }

    /** 同一位置（起止相同）只留一条，红线类优先；结果按位置排序。 */
    static List<Violation> dedupe(List<Violation> all) {
        List<Violation> sorted = new ArrayList<>(all);
        sorted.sort(Comparator.comparingInt(Violation::start)
                .thenComparingInt(Violation::end)
                .thenComparingInt(v -> generic(v.code()) ? 1 : 0));
        List<Violation> out = new ArrayList<>();
        for (Violation v : sorted) {
            Violation last = out.isEmpty() ? null : out.getLast();
            if (last != null && last.start() == v.start() && last.end() == v.end()) {
                continue;
            }
            out.add(v);
        }
        return List.copyOf(out);
    }

    private static boolean generic(String code) {
        return ContentRedLines.PROHIBITED_WORD.equals(code) || ContentRedLines.HEALTH_CLAIM.equals(code);
    }
}
