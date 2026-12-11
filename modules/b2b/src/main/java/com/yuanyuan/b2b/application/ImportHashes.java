package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.KbCategory;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.MediaItem;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

/** 导入内容的哈希（规范化内容的 SHA-256），用来判断后台有没有人工改过；规格表导入共用。 */
final class ImportHashes {

    private ImportHashes() {}

    /** 内容相关的字段：参考编号、类目、排序、展示内容、图片（key + 替代文本）。slug 与款、产品不参与（更新时不改）。 */
    private record ListingFingerprint(
            String refNo, long categoryId, int sort, ListingContent content, List<MediaItem> media) {}

    private record CategoryFingerprint(
            String slug,
            Bilingual name,
            Bilingual intro,
            String coverKey,
            Bilingual coverAlt,
            int sort,
            List<Long> rels) {}

    private record KbFingerprint(String category, int sort, Bilingual title, Bilingual body) {}

    static String listingHash(String ref, long categoryId, int sort, ListingContent content, List<MediaItem> media) {
        return sha256(B2bJson.JSON.writeValueAsString(new ListingFingerprint(ref, categoryId, sort, content, media)));
    }

    static String categoryHash(
            String slug,
            Bilingual name,
            Bilingual intro,
            String coverKey,
            Bilingual coverAlt,
            int sort,
            List<Long> rels) {
        List<Long> sorted = rels == null ? List.of() : rels.stream().sorted().toList();
        return sha256(B2bJson.JSON.writeValueAsString(new CategoryFingerprint(
                slug, norm(name), norm(intro), coverKey, coverKey == null ? null : norm(coverAlt), sort, sorted)));
    }

    static String kbHash(KbCategory category, int sort, Bilingual title, Bilingual body) {
        return sha256(
                B2bJson.JSON.writeValueAsString(new KbFingerprint(category.name(), sort, norm(title), norm(body))));
    }

    private static Bilingual norm(Bilingual b) {
        return b == null ? new Bilingual("", "") : new Bilingual(ImportTexts.strip(b.en()), ImportTexts.strip(b.zh()));
    }

    static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
