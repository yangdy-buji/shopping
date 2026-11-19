package com.yuanyuan.product.application.listing;

import com.yuanyuan.product.api.ContentRuleScanApi;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Service;

/** {@link ContentRuleScanApi} 的实现：读 {@link ComplianceRuleBook} 的 30 秒快照（平台 SPI 计划 G1）。 */
@Service
class ContentRuleScanService implements ContentRuleScanApi {

    private final ComplianceRuleBook book;

    ContentRuleScanService(ComplianceRuleBook book) {
        this.book = book;
    }

    @Override
    public List<TextHit> scan(String text, Set<String> kinds) {
        return book.current().scanSpans(text, kinds).stream()
                .map(h -> new TextHit(h.ruleCode(), h.kind(), h.matched(), h.start(), h.end()))
                .toList();
    }

    @Override
    public boolean defines(String kind) {
        return book.current().defines(kind);
    }

    @Override
    public int ruleVersion() {
        return book.currentVersion();
    }
}
