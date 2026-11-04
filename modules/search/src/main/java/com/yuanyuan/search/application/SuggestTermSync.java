package com.yuanyuan.search.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.search.application.SearchCatalogSource.FrontendCategory;
import com.yuanyuan.search.domain.SearchTerms;
import com.yuanyuan.search.infrastructure.HotSearchTermMapper;
import com.yuanyuan.search.infrastructure.HotSearchTermRow;
import com.yuanyuan.search.infrastructure.SearchSuggestTermMapper;
import com.yuanyuan.search.infrastructure.SearchSuggestTermRow;
import com.yuanyuan.search.infrastructure.SuggestStore;
import com.yuanyuan.search.infrastructure.SuggestStore.TermDoc;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 把干预词（ADD）、已启用的热搜词与前台类目名同步到 suggest_term（设计“联想词另建索引”）。同一个词只留一条，优先级：运营干预词 → 类目名 → 热搜词。
 * 被隐藏或整词屏蔽的词不写入（读取时也会再过滤一次，规则变更不用等下次同步）。
 */
@Component
public class SuggestTermSync {

    static final int CATEGORY_WEIGHT = 30;
    static final int HOT_WEIGHT = 50;

    private final SearchSuggestTermMapper suggestTerms;
    private final HotSearchTermMapper hot;
    private final SearchCatalogSource source;
    private final TermRuleCache rules;
    private final SuggestStore store;

    SuggestTermSync(
            SearchSuggestTermMapper suggestTerms,
            HotSearchTermMapper hot,
            SearchCatalogSource source,
            TermRuleCache rules,
            SuggestStore store) {
        this.suggestTerms = suggestTerms;
        this.hot = hot;
        this.source = source;
        this.rules = rules;
        this.store = store;
    }

    public void syncAll() {
        store.sync(desired());
    }

    List<TermDoc> desired() {
        List<FrontendCategory> categories = source.frontendCategories();
        Map<Long, String> categoryNames = new HashMap<>();
        categories.forEach(c -> categoryNames.put(c.id(), c.name()));
        Map<String, TermDoc> byTerm = new LinkedHashMap<>();
        for (SearchSuggestTermRow r : suggestTerms.selectList(
                new QueryWrapper<SearchSuggestTermRow>().eq("status", "ACTIVE").eq("action", "ADD"))) {
            String name = r.targetCategoryId == null ? null : categoryNames.get(r.targetCategoryId);
            add(byTerm, r.term, name == null ? null : r.targetCategoryId, name, r.weight, "MANUAL");
        }
        for (FrontendCategory c : categories) {
            add(byTerm, c.name(), c.id(), c.name(), CATEGORY_WEIGHT, "CATEGORY");
        }
        for (HotSearchTermRow r : hot.selectList(new QueryWrapper<HotSearchTermRow>().eq("status", "ACTIVE"))) {
            add(byTerm, r.term, null, null, HOT_WEIGHT, "HOT");
        }
        return new ArrayList<>(byTerm.values());
    }

    private void add(
            Map<String, TermDoc> byTerm, String text, Long categoryId, String categoryName, int weight, String source) {
        String key = SearchTerms.normalize(text);
        if (key.isEmpty() || rules.hiddenFromSuggest(key) || byTerm.containsKey(key)) {
            return;
        }
        String id = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
        byTerm.put(key, new TermDoc(id, text, categoryId, categoryName, weight, source));
    }
}
