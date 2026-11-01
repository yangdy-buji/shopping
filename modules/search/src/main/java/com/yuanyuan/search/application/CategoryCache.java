package com.yuanyuan.search.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 前台类目树的短时缓存（60 秒）；数据源异常时沿用上一份快照。 */
@Component
public class CategoryCache {

    private static final Logger log = LoggerFactory.getLogger(CategoryCache.class);
    static final Duration TTL = Duration.ofSeconds(60);

    private final SearchCatalogSource source;
    private final Clock clock;
    private volatile CategoryTree tree;
    private volatile Instant loadedAt = Instant.MIN;

    public CategoryCache(SearchCatalogSource source, Clock clock) {
        this.source = source;
        this.clock = clock;
    }

    public CategoryTree tree() {
        Instant now = clock.instant();
        CategoryTree current = tree;
        if (current != null && loadedAt.plus(TTL).isAfter(now)) {
            return current;
        }
        try {
            current = new CategoryTree(source.frontendCategories());
            tree = current;
            loadedAt = now;
            return current;
        } catch (RuntimeException e) {
            if (tree != null) {
                log.warn("frontend categories unavailable, using cached tree: {}", e.toString());
                return tree;
            }
            throw e;
        }
    }

    public void invalidate() {
        loadedAt = Instant.MIN;
    }
}
