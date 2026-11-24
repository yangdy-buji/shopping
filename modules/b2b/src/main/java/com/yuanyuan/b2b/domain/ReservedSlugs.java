package com.yuanyuan.b2b.domain;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 站点旧跳转（站点仓库 public/_redirects）占用的商品链接名：Cloudflare Pages 先匹配 _redirects 再找文件，用了这些名字的商品页永远打不开。
 * 清单由站点脚本生成（contract/reserved-slugs.json），这里是原样拷贝，改跳转先改站点再 cp 过来。
 */
public final class ReservedSlugs {

    private static final Set<String> REDIRECTED = load();

    private ReservedSlugs() {}

    /** 这个链接名的商品页是站点旧跳转的来源。 */
    public static boolean redirected(String slug) {
        return slug != null && REDIRECTED.contains(slug);
    }

    private static Set<String> load() {
        try (InputStream in = Objects.requireNonNull(
                ReservedSlugs.class.getResourceAsStream("/b2b/reserved-slugs.json"), "reserved-slugs.json")) {
            JsonNode slugs = JsonMapper.builder().build().readTree(in).get("listingSlugs");
            Set<String> out = new HashSet<>();
            slugs.forEach(s -> out.add(s.asString()));
            return Set.copyOf(out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
