package com.yuanyuan.search.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.search.domain.SearchTerms;
import com.yuanyuan.search.infrastructure.HotSearchTermMapper;
import com.yuanyuan.search.infrastructure.HotSearchTermRow;
import com.yuanyuan.search.infrastructure.SearchQueryStatMapper;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 按近 7 天查询统计合成 STAT 热搜词（设计“热搜词由运营配置加按天统计的高频查询合成”）。热搜展示给所有买家，门槛：
 * 搜索次数不低于 search.hot-terms.min-count、最终零结果不超过一半、非疑似个人信息、未被屏蔽或隐藏；运营手工配置的词不被覆盖；
 * 运营下线的 STAT 词（OFFLINE）重算时不恢复；掉出榜单的 ACTIVE STAT 词删除。
 */
@Component
public class HotTermSynthesizer {

    static final int STAT_SORT_BASE = 1000;
    private static final int WINDOW_DAYS = 7;

    private final SearchQueryStatMapper stats;
    private final HotSearchTermMapper hot;
    private final TermRuleCache rules;
    private final SysConfig config;
    private final Clock clock;

    HotTermSynthesizer(
            SearchQueryStatMapper stats, HotSearchTermMapper hot, TermRuleCache rules, SysConfig config, Clock clock) {
        this.stats = stats;
        this.hot = hot;
        this.rules = rules;
        this.config = config;
        this.clock = clock;
    }

    public void synthesize() {
        int minCount = config.getInt("search.hot-terms.min-count", 20);
        int limit = config.getInt("search.hot-terms.stat-limit", 20);
        LocalDate today = LocalDate.ofInstant(clock.instant(), QueryStatRecorder.BIZ_ZONE);
        List<String> top = new ArrayList<>();
        for (SearchQueryStatMapper.QueryAgg a :
                stats.hotCandidates(today.minusDays(WINDOW_DAYS), minCount, limit * 3)) {
            if (top.size() < limit && !SearchTerms.looksSensitive(a.query()) && !rules.hiddenFromSuggest(a.query())) {
                top.add(a.query());
            }
        }
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        Map<String, HotSearchTermRow> existing = new HashMap<>();
        hot.selectList(new QueryWrapper<>()).forEach(r -> existing.put(r.term, r));
        for (int i = 0; i < top.size(); i++) {
            String term = top.get(i);
            HotSearchTermRow row = existing.get(term);
            if (row == null) {
                HotSearchTermRow insert = new HotSearchTermRow();
                insert.term = term;
                insert.source = "STAT";
                insert.sort = STAT_SORT_BASE + i;
                insert.status = "ACTIVE";
                insert.version = 0;
                insert.updatedBy = 0L;
                insert.createdAt = now;
                insert.updatedAt = now;
                hot.insert(insert);
            } else if ("STAT".equals(row.source) && row.sort != STAT_SORT_BASE + i) {
                hot.update(
                        null,
                        new UpdateWrapper<HotSearchTermRow>()
                                .eq("id", row.id)
                                .set("sort", STAT_SORT_BASE + i)
                                .set("updated_at", now)
                                .setSql("version = version + 1"));
            }
        }
        for (HotSearchTermRow row : existing.values()) {
            if ("STAT".equals(row.source) && "ACTIVE".equals(row.status) && !top.contains(row.term)) {
                hot.deleteById(row.id);
            }
        }
    }

    public int purgeStats() {
        int days = config.getInt("search.query-stat.retention-days", 400);
        LocalDate before =
                LocalDate.ofInstant(clock.instant(), QueryStatRecorder.BIZ_ZONE).minusDays(days);
        int total = 0;
        int n;
        do {
            n = stats.purgeBefore(before);
            total += n;
        } while (n > 0);
        return total;
    }
}
