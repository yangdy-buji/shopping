package com.yuanyuan.product.application.listing;

import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.ListingError;
import com.yuanyuan.product.api.ListingProtocolApi.FieldDoc;
import com.yuanyuan.product.api.ListingSkillPackApi;
import com.yuanyuan.product.domain.listing.IssueCode;
import com.yuanyuan.product.domain.listing.ListingCatalog;
import com.yuanyuan.product.domain.listing.ListingSpecGenerator;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

/**
 * 发品技能包：源码在 resources/listing/skill，参考文档（字段字典、Issue 代码表、JSON Schema）与常用类目模板在运行时由同一套规范生成，
 * 与校验器保持一致；整包按固定时间戳打包，内容不变时 sha256 不变。按公网根地址缓存 10 分钟。
 *
 * <p>一期 dev 由应用直接托管；上线后由 CI 生成同样的目录发布到对象存储 + CDN（发布记录表 listing_skill_release 随运营后台“技能包发布”上线）。
 */
@Service
class ListingSkillPackService implements ListingSkillPackApi {

    static final String VERSION = "1.0.0";
    static final String MAJOR_ALIAS = "v1";
    static final String ZIP = "listing-skill.zip";
    private static final String ROOT = "listing/skill/";
    private static final List<String> STATIC_FILES = List.of(
            "SKILL.md",
            "CHANGELOG.md",
            "reference/compliance.md",
            "examples/keyboard.md",
            "scripts/check_listing.py",
            "templates/README.md");
    private static final Set<String> VERSIONS = Set.of(VERSION, MAJOR_ALIAS, "latest");
    private static final Duration TTL = Duration.ofMinutes(10);
    /** zip 条目的固定时间，保证同内容同校验和。 */
    private static final long ZIP_TIME = Instant.parse("2026-11-13T00:00:00Z").toEpochMilli();

    private final ListingCatalogSource catalog;
    private final List<Long> templateCategoryIds;
    private final ListingSpecGenerator specs = new ListingSpecGenerator();
    private final Map<String, Pack> cache = new ConcurrentHashMap<>();

    record Pack(Map<String, byte[]> files, byte[] zip, String zipSha, Instant builtAt) {}

    ListingSkillPackService(
            ListingCatalogSource catalog,
            @Value("${shop.listing.skill.template-category-ids:}") String templateCategoryIds) {
        this.catalog = catalog;
        this.templateCategoryIds = java.util.Arrays.stream(templateCategoryIds.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(Long::parseLong)
                .toList();
    }

    @Override
    public String currentVersion() {
        return VERSION;
    }

    @Override
    public SkillFile file(String version, String path, String baseUrl) {
        if (!VERSIONS.contains(version) || path == null || path.contains("..")) {
            throw new BizException(ListingError.LISTING_SKILL_FILE_NOT_FOUND);
        }
        Pack pack = pack(baseUrl);
        if (path.equals(ZIP)) {
            return new SkillFile(ZIP, "application/zip", pack.zip(), pack.zipSha());
        }
        if (path.equals(ZIP + ".sha256")) {
            byte[] b = (pack.zipSha() + "  " + ZIP + "\n").getBytes(StandardCharsets.UTF_8);
            return new SkillFile(path, "text/plain; charset=utf-8", b, sha256(b));
        }
        byte[] b = pack.files().get(path);
        if (b == null) {
            throw new BizException(ListingError.LISTING_SKILL_FILE_NOT_FOUND);
        }
        return new SkillFile(path, contentType(path), b, sha256(b));
    }

    @Override
    public String discoveryJson(String baseUrl) {
        Pack pack = pack(baseUrl);
        return """
                {
                  "skills": [
                    {
                      "name": "listing-publisher",
                      "version": "%s",
                      "entry": "%s/skills/listing/v1/SKILL.md",
                      "archive": "%s/skills/listing/%s/listing-skill.zip",
                      "sha256": "%s"
                    }
                  ],
                  "mcp": { "url": "%s/mcp", "auth": "api-key", "available": false },
                  "openapi": "%s/v3/api-docs/open"
                }
                """.formatted(VERSION, baseUrl, baseUrl, VERSION, pack.zipSha(), baseUrl, baseUrl);
    }

    @Override
    public String llmsTxt(String baseUrl) {
        return """
                # Marketplace open platform

                > Merchants' agents publish products by submitting Listing Markdown documents (listing-md/v1).

                ## Skills
                - [Listing publisher skill](%1$s/skills/listing/v1/SKILL.md): how to write, validate and submit listings
                - [Skill package (zip)](%1$s/skills/listing/v1/listing-skill.zip) and [checksum](%1$s/skills/listing/v1/listing-skill.zip.sha256)

                ## API
                - [OpenAPI](%1$s/v3/api-docs/open)
                - Category spec: %1$s/open/listing/v1/spec?categoryId=...
                - Category search: %1$s/open/listing/v1/categories?query=...
                - Discovery: %1$s/.well-known/agent-skills.json
                """.formatted(baseUrl);
    }

    private Pack pack(String baseUrl) {
        Pack p = cache.get(baseUrl);
        if (p != null && p.builtAt().plus(TTL).isAfter(Instant.now())) {
            return p;
        }
        Pack built = build(baseUrl);
        cache.put(baseUrl, built);
        return built;
    }

    Pack build(String baseUrl) {
        String domain = baseUrl.replaceFirst("^https?://", "");
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (String f : STATIC_FILES) {
            String text =
                    read(ROOT + f).replace("https://<platform-domain>", baseUrl).replace("<platform-domain>", domain);
            files.put(f, text.getBytes(StandardCharsets.UTF_8));
        }
        files.put("reference/fields.md", fieldsMd().getBytes(StandardCharsets.UTF_8));
        files.put("reference/issue-codes.md", issueCodesMd().getBytes(StandardCharsets.UTF_8));
        files.put(
                "reference/listing-md-v1.schema.json",
                specs.genericSchemaResolved().getBytes(StandardCharsets.UTF_8));
        for (Long id : templateCategoryIds) {
            catalog.findCategory(id)
                    .filter(c -> c.leaf() && c.enabled())
                    .ifPresent(c -> files.put(
                            "templates/" + c.id() + ".md",
                            specs.template(c, specs.etag(c)).getBytes(StandardCharsets.UTF_8)));
        }
        byte[] zip = zip(files);
        return new Pack(files, zip, sha256(zip), Instant.now());
    }

    private static byte[] zip(Map<String, byte[]> files) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> e : files.entrySet()) {
                ZipEntry entry = new ZipEntry("listing-skill/" + e.getKey());
                entry.setTime(ZIP_TIME);
                z.putNextEntry(entry);
                z.write(e.getValue());
                z.closeEntry();
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    String fieldsMd() {
        ListingCatalog.Category generic = new ListingCatalog.Category(
                0, "<leaf category>", "<category path>", true, true, null, Set.of(), false, List.of());
        StringBuilder md = new StringBuilder("# Front matter fields (listing-md/v1)\n\n");
        md.append(
                        "Category attributes (`attributes.<code>`, `variants[].variantAttrs.<code>`) differ per category: fetch the spec for")
                .append(
                        " the exact codes, allowed values, units and required flags. Required compliance fields also depend on the category.\n\n");
        md.append(
                "| Path | Type | Required | Unit | Allowed values | Description |\n| --- | --- | --- | --- | --- | --- |\n");
        for (FieldDoc f : specs.fields(generic)) {
            List<String> allowed = f.path().equals("categoryId") ? List.of() : f.allowedValues();
            md.append("| `")
                    .append(f.path())
                    .append("` | ")
                    .append(f.type())
                    .append(" | ")
                    .append(f.required() ? "yes" : "no")
                    .append(" | ")
                    .append(f.unit() == null ? "" : f.unit())
                    .append(" | ")
                    .append(String.join(", ", allowed))
                    .append(" | ")
                    .append(f.description().replace("|", "\\|"))
                    .append(" |\n");
        }
        md.append("\n## Body sections (fixed order)\n\n");
        ListingSpecGenerator.BODY_RULES.forEach((k, v) ->
                md.append("- **## ").append(k).append("**: ").append(v).append('\n'));
        return md.toString();
    }

    static String issueCodesMd() {
        StringBuilder md = new StringBuilder("# Issue codes\n\n");
        md.append("Every issue has `code`, `severity` (ERROR blocks submission, WARNING does not), `location` ")
                .append(
                        "(`kind` FRONTMATTER with `path`, or SECTION with `section`; `line` in your document), `message`, `expected` and `suggestion`.\n\n");
        md.append("| Code | Layer | Severity | Meaning | How to fix |\n| --- | --- | --- | --- | --- |\n");
        for (IssueCode c : IssueCode.values()) {
            md.append("| ")
                    .append(c.name())
                    .append(" | ")
                    .append(c.layer() == IssueCode.Layer.SYNC ? "validation" : "review")
                    .append(" | ")
                    .append(c.defaultSeverity())
                    .append(" | ")
                    .append(c.defaultMessage())
                    .append(" | ")
                    .append(c.suggestion())
                    .append(" |\n");
        }
        return md.toString();
    }

    private static String read(String path) {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String contentType(String path) {
        if (path.endsWith(".md")) {
            return "text/markdown; charset=utf-8";
        }
        if (path.endsWith(".json")) {
            return "application/json";
        }
        if (path.endsWith(".py")) {
            return "text/x-python; charset=utf-8";
        }
        return "text/plain; charset=utf-8";
    }

    static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
