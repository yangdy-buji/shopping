package com.yuanyuan.search.infrastructure;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import java.time.Clock;
import java.time.Duration;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * OpenSearch 访问组件。启动时不连接 OpenSearch（不可用不阻止应用启动，搜索接口返回 503、索引写入由事件重试）；
 * 健康指示器 opensearch 如实反映可用性，但不在 readiness 组内，不会让实例下线。
 */
@Configuration(proxyBeanMethods = false)
public class SearchInfrastructureConfiguration {

    @Bean
    OpenSearchClient openSearchClient(
            @Value("${shop.search.opensearch.url:http://localhost:9200}") String url,
            @Value("${shop.search.opensearch.query-timeout:PT1S}") Duration queryTimeout,
            @Value("${shop.search.opensearch.write-timeout:PT30S}") Duration writeTimeout) {
        return new OpenSearchClient(
                url, queryTimeout, writeTimeout, JsonMapper.builder().build());
    }

    @Bean
    OpenSearchBreaker openSearchBreaker(
            @Value("${shop.search.breaker.window:PT1M}") Duration window,
            @Value("${shop.search.breaker.failure-rate:50}") float failureRate,
            @Value("${shop.search.breaker.minimum-calls:10}") int minimumCalls,
            @Value("${shop.search.breaker.open-wait:PT30S}") Duration openWait) {
        return new OpenSearchBreaker(window, failureRate, minimumCalls, openWait);
    }

    @Bean
    ItemIndexStore itemIndexStore(
            OpenSearchClient client,
            @Value("${shop.search.index.replicas:1}") int replicas,
            Clock clock,
            OpenSearchBreaker breaker,
            SearchSynonymMapper synonyms) {
        return new ItemIndexStore(
                client,
                replicas,
                clock,
                breaker,
                () ->
                        synonyms
                                .selectList(new QueryWrapper<SearchSynonymRow>()
                                        .eq("status", "ACTIVE")
                                        .orderByAsc("id"))
                                .stream()
                                .map(r -> r.terms)
                                .toList());
    }

    @Bean
    SuggestStore suggestStore(
            OpenSearchClient client,
            OpenSearchBreaker breaker,
            @Value("${shop.search.index.replicas:1}") int replicas) {
        return new SuggestStore(client, breaker, replicas);
    }

    @Bean
    ItemSearcher itemSearcher(ItemIndexStore store, OpenSearchClient client) {
        return new ItemSearcher(store, client.json());
    }

    @Bean
    RebuildLock searchRebuildLock(DataSource dataSource) {
        return new RebuildLock(dataSource, Duration.ofHours(1));
    }

    @Bean
    @ConditionalOnEnabledHealthIndicator("opensearch")
    HealthIndicator opensearchHealthIndicator(ItemIndexStore store) {
        return () -> store.healthy() ? Health.up().build() : Health.down().build();
    }
}
