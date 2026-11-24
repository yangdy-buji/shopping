package com.yuanyuan.b2b.domain;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 站点快照（schemaVersion 1；契约由站点仓库 contract/snapshot.schema.json 定，resources/b2b/ 下是原样拷贝）。
 * 字段顺序即 JSON 顺序；只放对外内容，没有内部 id、价格、操作人。
 */
public record SnapshotModel(
        int schemaVersion,
        String catalogVersion,
        String generatedAt,
        List<Category> categories,
        List<Listing> listings,
        List<Kb> kb,
        List<Redirect> redirects) {

    public static final int SCHEMA_VERSION = 1;

    /** 快照版本：UTC 时间 + 内容哈希前 8 位。 */
    public static final Pattern VERSION = Pattern.compile("[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}");

    /** key 相对环境前缀：media/{sha256}.{ext}。 */
    public record Image(String key, Bilingual alt) {}

    public record Category(String slug, int sort, Bilingual name, Bilingual intro, Image cover) {}

    public record Spec(Bilingual name, Bilingual value) {}

    /** 为空的文字由站点显示“按询盘确认”。 */
    public record Terms(Bilingual moq, Bilingual sample, Bilingual leadTime, Bilingual documents, Integer moqQty) {}

    public record Listing(
            String refNo,
            String slug,
            String category,
            int sort,
            Bilingual title,
            Bilingual shortText,
            Bilingual description,
            Bilingual badge,
            BilingualList highlights,
            BilingualList tags,
            Bilingual useCases,
            List<Spec> specs,
            Bilingual customization,
            BilingualList customOptions,
            BilingualList packaging,
            Terms terms,
            List<Image> images) {}

    public record Kb(String code, String category, int sort, Bilingual title, Bilingual body) {}

    public record Redirect(String from, String to) {}

    public SnapshotModel withVersion(String version) {
        return new SnapshotModel(schemaVersion, version, generatedAt, categories, listings, kb, redirects);
    }
}
