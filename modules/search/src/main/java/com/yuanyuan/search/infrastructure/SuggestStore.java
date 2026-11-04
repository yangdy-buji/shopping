package com.yuanyuan.search.infrastructure;

import com.yuanyuan.search.infrastructure.OpenSearchClient.OpenSearchUnavailableException;
import com.yuanyuan.search.infrastructure.OpenSearchClient.Response;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpMethod;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 联想词的 OpenSearch 访问：suggest_term 索引（干预词、热搜词、类目名）与商品索引的 suggest 字段，一次 _msearch 取回（目标 50 毫秒）。
 * suggest_term 是固定索引（不走别名重建）：按主键覆盖写入，不在期望集合里的文档删除。
 */
public class SuggestStore {

    static final String INDEX = "suggest_term";
    private static final int MAX_DOCS = 10_000;

    private final OpenSearchClient client;
    private final OpenSearchBreaker breaker;
    private final int replicas;

    public SuggestStore(OpenSearchClient client, OpenSearchBreaker breaker, int replicas) {
        this.client = client;
        this.breaker = breaker;
        this.replicas = replicas;
    }

    /** @param categoryId 可直达的前台类目；为空表示只有词 */
    public record Hit(String text, Long categoryId, String categoryName) {}

    public record TermDoc(String id, String text, Long categoryId, String categoryName, int weight, String source) {}

    /** 合并返回：suggest_term 在前（运营词优先），商品索引在后。 */
    public List<Hit> suggest(String prefix, int size) {
        String ndjson = header(INDEX)
                + completion(prefix, "term", size, true)
                + header(ItemIndexStore.ALIAS)
                + completion(prefix, "suggest", size, false);
        Response r = breaker.call(() -> {
            Response res = client.msearch(ndjson);
            if (!res.ok()) {
                throw new OpenSearchUnavailableException("suggest failed: " + res.status());
            }
            return res;
        });
        List<Hit> out = new ArrayList<>();
        for (JsonNode resp : r.body().path("responses")) {
            for (JsonNode entry : resp.path("suggest").path("s")) {
                for (JsonNode option : entry.path("options")) {
                    JsonNode source = option.path("_source");
                    String text =
                            source.path("text").asString(option.path("text").asString());
                    String category = source.path("target_category_id").asString("");
                    out.add(new Hit(
                            text,
                            category.isEmpty() ? null : Long.valueOf(category),
                            category.isEmpty()
                                    ? null
                                    : source.path("category_name").asString(null)));
                }
            }
        }
        return out;
    }

    private String header(String index) {
        ObjectNode h = client.json().createObjectNode();
        h.put("index", index);
        h.put("ignore_unavailable", true);
        return client.json().writeValueAsString(h) + "\n";
    }

    private String completion(String prefix, String field, int size, boolean withSource) {
        ObjectNode body = client.json().createObjectNode();
        if (withSource) {
            body.putArray("_source").add("text").add("target_category_id").add("category_name");
        } else {
            body.put("_source", false);
        }
        ObjectNode s = body.putObject("suggest").putObject("s");
        s.put("prefix", prefix);
        s.putObject("completion").put("field", field).put("size", size).put("skip_duplicates", true);
        return client.json().writeValueAsString(body) + "\n";
    }

    /** 把 suggest_term 同步为期望集合（幂等）。索引不存在时创建。 */
    public void sync(List<TermDoc> docs) {
        ensureIndex();
        Set<String> existing = existingIds();
        StringBuilder nd = new StringBuilder();
        Set<String> wanted = new HashSet<>();
        for (TermDoc d : docs) {
            wanted.add(d.id());
            ObjectNode meta = client.json().createObjectNode();
            meta.putObject("index").put("_index", INDEX).put("_id", d.id());
            nd.append(client.json().writeValueAsString(meta)).append('\n');
            ObjectNode doc = client.json().createObjectNode();
            ObjectNode term = doc.putObject("term");
            term.putArray("input").add(d.text());
            term.put("weight", d.weight());
            doc.put("text", d.text());
            doc.put("target_category_id", d.categoryId() == null ? null : String.valueOf(d.categoryId()));
            doc.put("category_name", d.categoryName());
            doc.put("source", d.source());
            nd.append(client.json().writeValueAsString(doc)).append('\n');
        }
        for (String id : existing) {
            if (!wanted.contains(id)) {
                ObjectNode meta = client.json().createObjectNode();
                meta.putObject("delete").put("_index", INDEX).put("_id", id);
                nd.append(client.json().writeValueAsString(meta)).append('\n');
            }
        }
        if (!nd.isEmpty()) {
            Response r = client.bulk(nd.toString());
            if (!r.ok() || r.body().path("errors").asBoolean(false)) {
                throw new IllegalStateException("suggest_term sync failed: " + r.status());
            }
        }
        Response refreshed = client.write(HttpMethod.POST, "/" + INDEX + "/_refresh", null);
        if (!refreshed.ok()) {
            throw new IllegalStateException("suggest_term refresh failed: " + refreshed.status());
        }
    }

    private Set<String> existingIds() {
        ObjectNode body = client.json().createObjectNode();
        body.put("size", MAX_DOCS);
        body.put("_source", false);
        Response r = client.write(HttpMethod.POST, "/" + INDEX + "/_search", body);
        if (!r.ok()) {
            throw new IllegalStateException("suggest_term list failed: " + r.status());
        }
        Set<String> ids = new HashSet<>();
        for (JsonNode hit : r.body().path("hits").path("hits")) {
            ids.add(hit.path("_id").asString());
        }
        return ids;
    }

    private void ensureIndex() {
        Response head = client.write(HttpMethod.GET, "/" + INDEX, null);
        if (head.ok()) {
            return;
        }
        ObjectNode body = (ObjectNode) client.json().readTree(mapping());
        ((ObjectNode) body.get("settings")).put("number_of_replicas", replicas);
        Response r = client.write(HttpMethod.PUT, "/" + INDEX, body);
        boolean exists = r.status() == 400
                && r.body().path("error").path("type").asString("").equals("resource_already_exists_exception");
        if (!r.ok() && !exists) {
            throw new IllegalStateException("create suggest_term failed: " + r.status());
        }
    }

    private static String mapping() {
        try (InputStream in = SuggestStore.class.getResourceAsStream("/search/suggest-term-index.json")) {
            if (in == null) {
                throw new IllegalStateException("missing /search/suggest-term-index.json");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
