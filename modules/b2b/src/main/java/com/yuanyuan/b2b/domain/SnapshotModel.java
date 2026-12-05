package com.yuanyuan.b2b.domain;

import com.fasterxml.jackson.annotation.JsonInclude;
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
            List<Image> images,
            @JsonInclude(JsonInclude.Include.NON_NULL) Bilingual ingredients,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<Variant> variants,
            @JsonInclude(JsonInclude.Include.NON_NULL) List<Image> detailImages) {

        /** 没有成分、可选款式、详情图的商品（b2b-#44 之前的字段）。 */
        public Listing(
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
                List<Image> images) {
            this(
                    refNo,
                    slug,
                    category,
                    sort,
                    title,
                    shortText,
                    description,
                    badge,
                    highlights,
                    tags,
                    useCases,
                    specs,
                    customization,
                    customOptions,
                    packaging,
                    terms,
                    images,
                    null,
                    null,
                    null);
        }
    }

    /**
     * 可选款式的一款（b2b-#44）。ingredients / variants / detailImages 没有内容时为 null、不进 JSON（旧快照与哈希不变）。
     *
     * @param code 条码，没有为空串；image 没有为 null（不进 JSON）
     */
    public record Variant(
            Bilingual name,
            String code,
            @JsonInclude(JsonInclude.Include.NON_NULL) Image image) {}

    public record Kb(String code, String category, int sort, Bilingual title, Bilingual body) {}

    public record Redirect(String from, String to) {}

    public SnapshotModel withVersion(String version) {
        return new SnapshotModel(schemaVersion, version, generatedAt, categories, listings, kb, redirects);
    }
}
