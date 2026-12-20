package com.yuanyuan.search.infrastructure;

import com.yuanyuan.search.domain.ItemDocument;
import com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException;
import com.yuanyuan.search.infrastructure.OpenSearchClient.Response;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 商品索引的存储操作：对外读走别名 item；写入直接写到全部 item_v* 物理索引（重建期间新旧索引都收到增量，切别名后不丢更新）。
 *
 * <p>每次写入带 external version（回查开始时刻的毫秒数）：并发重建同一产品时，较早回查得到的旧数据不会覆盖较新的写入。
 * 写入前先确保别名存在，避免 OpenSearch 自动建出名为 item 的普通索引。
 */
public class ItemIndexStore {

    private static final Logger log = LoggerFactory.getLogger(ItemIndexStore.class);

    public static final String ALIAS = "item";
    public static final String PREFIX = "item_v";
    static final String BOOTSTRAP_INDEX = PREFIX + "1";
    private static final DateTimeFormatter VERSION_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS").withZone(ZoneOffset.UTC);

    private final OpenSearchClient client;
    private final int replicas;
    private final Clock clock;
    private final OpenSearchBreaker breaker;
    private final Supplier<List<String>> synonyms;
    private volatile boolean aliasEnsured;

    /** @param synonyms 建索引时写入分析器的同义词（search_synonym 已启用的行）；空列表保留映射里的默认值 */
    public ItemIndexStore(
            OpenSearchClient client,
            int replicas,
            Clock clock,
            OpenSearchBreaker breaker,
            Supplier<List<String>> synonyms) {
        this.client = client;
        this.replicas = replicas;
        this.clock = clock;
        this.breaker = breaker;
        this.synonyms = synonyms;
    }

    /** 新的物理索引名：item_v{UTC 时间戳}。 */
    public String newIndexName() {
        return PREFIX + VERSION_FORMAT.format(clock.instant());
    }

    /** 建物理索引（映射见 resources/search/item-index.json，副本数按环境配置）。已存在视为成功。 */
    public void createIndex(String name) {
        ObjectNode body = (ObjectNode) client.json().readTree(mappingJson());
        ((ObjectNode) body.get("settings")).put("number_of_replicas", replicas);
        applySynonyms(body, synonyms.get());
        Response r = client.write(HttpMethod.PUT, "/" + name, body);
        if (!r.ok() && !isAlreadyExists(r)) {
            throw new IllegalStateException("create index " + name + " failed: " + r.status() + " " + r.body());
        }
    }

    /**
     * 打开状态的索引不能改内联同义词（分析器是静态设置），所以同义词只在建索引时写入：保存后经全量重建（或每日重建）生效。
     * 表里没有启用的同义词时保留映射的默认值，避免空的 synonyms 配置。
     */
    static void applySynonyms(ObjectNode body, List<String> terms) {
        if (terms == null || terms.isEmpty()) {
            return;
        }
        ObjectNode filter = (ObjectNode)
                body.path("settings").path("analysis").path("filter").path("en_synonyms");
        ArrayNode arr = filter.putArray("synonyms");
        terms.forEach(arr::add);
    }

    static String mappingJson() {
        try (InputStream in = ItemIndexStore.class.getResourceAsStream("/search/item-index.json")) {
            if (in == null) {
                throw new IllegalStateException("missing /search/item-index.json");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static boolean isAlreadyExists(Response r) {
        return r.status() == 400
                && r.body().path("error").path("type").asString("").equals("resource_already_exists_exception");
    }

    /** 别名不存在时建初始索引并挂上别名（幂等，多实例并发安全：初始索引名固定）。 */
    public void ensureAlias() {
        if (aliasEnsured) {
            return;
        }
        if (aliasIndex() == null) {
            createIndex(BOOTSTRAP_INDEX);
            if (aliasIndex() == null) {
                ObjectNode body = client.json().createObjectNode();
                body.putArray("actions")
                        .addObject()
                        .putObject("add")
                        .put("index", BOOTSTRAP_INDEX)
                        .put("alias", ALIAS);
                Response r = client.write(HttpMethod.POST, "/_aliases", body);
                if (!r.ok()) {
                    throw new IllegalStateException("add alias failed: " + r.status() + " " + r.body());
                }
                log.info("search index bootstrapped: {} -> {}", ALIAS, BOOTSTRAP_INDEX);
            }
        }
        aliasEnsured = true;
    }

    /**
     * 是否还从未完成过全量重建：别名不存在，或仍指向增量写入时自动引导出的初始索引 item_v1
     * （全量重建产生的索引名是 item_v{时间戳}，切换后删除 item_v1）。OpenSearch 不可达时抛异常。
     */
    public boolean needsInitialBuild() {
        String current = aliasIndex();
        return current == null || BOOTSTRAP_INDEX.equals(current);
    }

    /** 别名 item 当前指向的索引；没有别名为空。 */
    public String aliasIndex() {
        Response r = client.query(HttpMethod.GET, "/_alias/" + ALIAS, null);
        if (r.status() == 404) {
            return null;
        }
        requireOk(r, "get alias");
        var names = r.body().propertyNames().iterator();
        return names.hasNext() ? names.next() : null;
    }

    /** 全部 item_v* 物理索引（按名称排序）。 */
    public List<String> physicalIndices() {
        Response r = client.query(HttpMethod.GET, "/_cat/indices/" + PREFIX + "*?format=json&h=index", null);
        if (r.status() == 404) {
            return List.of();
        }
        requireOk(r, "list indices");
        List<String> out = new ArrayList<>();
        for (JsonNode n : r.body()) {
            out.add(n.path("index").asString());
        }
        out.sort(String::compareTo);
        return out;
    }

    private List<String> writeTargets() {
        ensureAlias();
        List<String> targets = physicalIndices();
        if (targets.isEmpty()) {
            // 索引被外部删除：重新引导
            aliasEnsured = false;
            ensureAlias();
            targets = physicalIndices();
        }
        return targets;
    }

    /** 写入或删除一个产品文档（doc 为空即删除），写到全部物理索引。 */
    public void put(long productId, ItemDocument doc, long version) {
        writeBulk(
                writeTargets(),
                doc == null
                        ? Map.of(productId, Versioned.delete(version))
                        : Map.of(productId, Versioned.index(doc, version)));
    }

    /** 批量写到指定物理索引（全量重建导入）。 */
    public void bulkIndex(String index, Collection<ItemDocument> docs, long version) {
        Map<Long, Versioned> ops = new java.util.LinkedHashMap<>();
        for (ItemDocument d : docs) {
            ops.put(d.productId(), Versioned.index(d, version));
        }
        writeBulk(List.of(index), ops);
    }

    record Versioned(ItemDocument doc, long version) {
        static Versioned index(ItemDocument doc, long version) {
            return new Versioned(doc, version);
        }

        static Versioned delete(long version) {
            return new Versioned(null, version);
        }
    }

    private void writeBulk(List<String> indices, Map<Long, Versioned> ops) {
        if (ops.isEmpty() || indices.isEmpty()) {
            return;
        }
        StringBuilder nd = new StringBuilder();
        for (String index : indices) {
            for (var e : ops.entrySet()) {
                ObjectNode meta = client.json().createObjectNode();
                ObjectNode action = meta.putObject(e.getValue().doc() == null ? "delete" : "index");
                action.put("_index", index)
                        .put("_id", String.valueOf(e.getKey()))
                        .put("version", e.getValue().version())
                        .put("version_type", "external_gte");
                nd.append(client.json().writeValueAsString(meta)).append('\n');
                if (e.getValue().doc() != null) {
                    nd.append(client.json()
                                    .writeValueAsString(
                                            ItemDocumentJson.toJson(e.getValue().doc(), client.json())))
                            .append('\n');
                }
            }
        }
        Response r = client.bulk(nd.toString());
        requireOk(r, "bulk");
        if (r.body().path("errors").asBoolean(false)) {
            List<String> failures = new ArrayList<>();
            for (JsonNode item : r.body().path("items")) {
                JsonNode result = item.values().iterator().next();
                int status = result.path("status").asInt();
                // 409：已有更新的版本；404：删除不存在的文档。两者都是期望内的结果
                if (status >= 300 && status != 409 && status != 404) {
                    failures.add(result.path("_index").asString() + "/"
                            + result.path("_id").asString() + ": " + result.path("error"));
                }
            }
            if (!failures.isEmpty()) {
                throw new IllegalStateException("bulk write failed: " + failures);
            }
        }
    }

    public void refresh(String index) {
        requireOk(client.write(HttpMethod.POST, "/" + index + "/_refresh", null), "refresh");
    }

    public long count(String index) {
        Response r = client.query(HttpMethod.GET, "/" + index + "/_count", null);
        if (r.status() == 404) {
            return 0;
        }
        requireOk(r, "count");
        return r.body().path("count").asLong();
    }

    /** 原子切换别名到 newIndex，再删除其余 item_v* 索引。 */
    public void switchAlias(String newIndex) {
        ObjectNode body = client.json().createObjectNode();
        ArrayNode actions = body.putArray("actions");
        String current = aliasIndex();
        if (current != null) {
            actions.addObject().putObject("remove").put("index", current).put("alias", ALIAS);
        }
        actions.addObject().putObject("add").put("index", newIndex).put("alias", ALIAS);
        requireOk(client.write(HttpMethod.POST, "/_aliases", body), "switch alias");
        aliasEnsured = true;
        for (String index : orphans(physicalIndices(), newIndex)) {
            deleteIndex(index);
        }
    }

    /**
     * 删除不是别名当前指向的 item_v*（全量重建持锁后、建新索引前调用）：上次重建被杀或抛 Error 时新建的物理索引没人删，
     * 增量写入会一直多写一份。调用方必须持有重建锁，否则会删掉另一实例正在导入的索引。
     *
     * @return 删掉的索引名
     */
    public List<String> deleteOrphans() {
        List<String> orphans = orphans(physicalIndices(), aliasIndex());
        for (String index : orphans) {
            deleteIndex(index);
        }
        return orphans;
    }

    /**
     * 要删的物理索引：除别名当前指向的以外全部。别名还不存在时（首次引导）保留初始索引 item_v1——另一实例的增量写入可能刚建好它、
     * 正要挂别名（{@link #ensureAlias}），删了会让挂别名失败。
     *
     * @param current 别名当前指向的索引；没有别名为 null
     */
    static List<String> orphans(List<String> physical, String current) {
        String keep = current == null ? BOOTSTRAP_INDEX : current;
        return physical.stream().filter(index -> !index.equals(keep)).toList();
    }

    public void deleteIndex(String index) {
        Response r = client.write(HttpMethod.DELETE, "/" + index, null);
        if (!r.ok() && r.status() != 404) {
            throw new IllegalStateException("delete index " + index + " failed: " + r.status());
        }
    }

    /** 查询别名（1 秒超时）。别名还不存在时返回 null（视为空结果）。 */
    public JsonNode search(JsonNode body) {
        return breaker.call(() -> {
            Response r = client.query(HttpMethod.POST, "/" + ALIAS + "/_search", body);
            if (r.status() == 404) {
                return null;
            }
            // 5xx 与限流算不可用（计入熔断、走降级）；错误信息不带响应体，响应体可能回显查询词
            if (r.status() >= 500 || r.status() == 429) {
                throw new OpenSearchUnavailableException("search failed: " + r.status());
            }
            if (!r.ok()) {
                throw new IllegalStateException("search failed: " + r.status());
            }
            return r.body();
        });
    }

    /**
     * 数据节点里最高的磁盘使用率（百分比）。OpenSearch 默认水位：85% 不再分配新分片，90% 迁移分片，95% 索引只读。
     * 查询失败或拿不到时返回 -1。
     */
    public int diskUsedPercent() {
        try {
            Response r = client.query(HttpMethod.GET, "/_cat/allocation?format=json&h=node,disk.percent", null);
            if (!r.ok()) {
                return -1;
            }
            int max = -1;
            for (JsonNode n : r.body()) {
                max = Math.max(max, n.path("disk.percent").asInt(-1));
            }
            return max;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** 集群或索引上是否有写入块（磁盘水位触发的只读、禁止建索引）：1 有，0 无，查询失败 -1。 */
    public int writeBlocked() {
        try {
            Response r = client.query(HttpMethod.GET, "/_cluster/state/blocks", null);
            if (!r.ok()) {
                return -1;
            }
            JsonNode blocks = r.body().path("blocks");
            return blocks.path("global").isEmpty() && blocks.path("indices").isEmpty() ? 0 : 1;
        } catch (RuntimeException e) {
            return -1;
        }
    }

    /** 集群健康：green / yellow 视为可用。 */
    public boolean healthy() {
        try {
            Response r = client.query(HttpMethod.GET, "/_cluster/health", null);
            String status = r.body().path("status").asString("");
            return r.ok() && ("green".equals(status) || "yellow".equals(status));
        } catch (OpenSearchUnavailableException e) {
            return false;
        }
    }

    private static void requireOk(Response r, String what) {
        if (!r.ok()) {
            throw new IllegalStateException(what + " failed: " + r.status() + " " + r.body());
        }
    }
}
