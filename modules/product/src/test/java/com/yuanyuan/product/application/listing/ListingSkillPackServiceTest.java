package com.yuanyuan.product.application.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.ListingSkillPackApi.SkillFile;
import com.yuanyuan.product.domain.listing.ListingCatalog;
import com.yuanyuan.product.domain.listing.ListingDocument;
import com.yuanyuan.product.domain.listing.ListingMarkdownParser;
import com.yuanyuan.product.domain.listing.ListingSpecGenerator;
import com.yuanyuan.product.domain.listing.ListingValidator;
import com.yuanyuan.product.domain.listing.ValidationLookups;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;

class ListingSkillPackServiceTest {

    static final ListingCatalog.Category CAT = new ListingCatalog.Category(
            1203,
            "Keyboards",
            "Electronics > Keyboards",
            true,
            true,
            null,
            Set.of(),
            false,
            List.of(new ListingCatalog.Attribute(
                    "color", "Color", "VARIANT", "SINGLE", null, false, List.of("Black"))));

    final ListingCatalogSource catalog = new ListingCatalogSource() {
        @Override
        public Optional<ListingCatalog.Category> findCategory(long categoryId) {
            return categoryId == 1203 ? Optional.of(CAT) : Optional.empty();
        }

        @Override
        public List<ListingCatalog.Category> searchLeafCategories(String query, int limit) {
            return List.of(CAT);
        }

        @Override
        public Optional<ListingCatalog.Brand> findBrand(String name) {
            return Optional.empty();
        }

        @Override
        public Optional<ListingCatalog.GtinMapping> findProductByGtin(String gtin14) {
            return Optional.empty();
        }

        @Override
        public Optional<ListingCatalog.SkuOwner> findOfferBySellerSku(long sellerId, String sellerSku) {
            return Optional.empty();
        }

        @Override
        public boolean warrantyTermsUsable(long sellerId, long warrantyTermsId) {
            return false;
        }

        @Override
        public Map<Long, String> offerStatuses(Collection<Long> offerIds) {
            return Map.of();
        }
    };

    final ListingSkillPackService service = new ListingSkillPackService(catalog, "1203, 999", noReleases());

    static SkillReleaseCatalog noReleases() {
        return org.mockito.Mockito.mock(SkillReleaseCatalog.class);
    }

    @Test
    void filesReplaceDomainAndZipIsDeterministic() throws Exception {
        SkillFile skill = service.file("v1", "SKILL.md", "https://open.example.com");
        String text = new String(skill.content(), StandardCharsets.UTF_8);
        assertThat(text)
                .contains("https://open.example.com/open/listing/v1/spec")
                .doesNotContain("<platform-domain>");
        assertThat(skill.contentType()).startsWith("text/markdown");

        SkillFile zip = service.file("1.7.0", "listing-skill.zip", "https://open.example.com");
        List<String> names = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip.content()))) {
            for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                names.add(e.getName());
            }
        }
        assertThat(names)
                .contains(
                        "listing-skill/SKILL.md",
                        "listing-skill/reference/fields.md",
                        "listing-skill/reference/issue-codes.md",
                        "listing-skill/reference/listing-md-v1.schema.json",
                        "listing-skill/examples/1203.md",
                        "listing-skill/scripts/check_listing.py",
                        "listing-skill/templates/README.md",
                        "listing-skill/templates/1203.md");
        // 不再分发与真实类目不符的静态示例；README 与实际内容一致（999 不存在，不列出）
        assertThat(names).doesNotContain("listing-skill/examples/keyboard.md", "listing-skill/templates/999.md");
        String readme = new String(
                service.file("v1", "templates/README.md", "https://open.example.com")
                        .content(),
                StandardCharsets.UTF_8);
        assertThat(readme)
                .contains("| Electronics > Keyboards | `\"1203\"` | templates/1203.md | examples/1203.md |")
                .contains("https://open.example.com/open/listing/v1/spec?categoryId=<id>")
                .contains("frontmatterSchema")
                .doesNotContain("999");
        assertThat(service.build("https://open.example.com").zipSha()).isEqualTo(zip.sha256());
        assertThat(new String(
                        service.file("latest", "listing-skill.zip.sha256", "https://open.example.com")
                                .content(),
                        StandardCharsets.UTF_8))
                .startsWith(zip.sha256());
        assertThat(service.discoveryJson("https://open.example.com")).contains(zip.sha256());
        assertThat(service.llmsTxt("https://open.example.com"))
                .contains("https://open.example.com/skills/listing/v1/SKILL.md");
        assertThat(service.file("v1", "reference/listing-md-v1.schema.json", "https://x")
                        .contentType())
                .isEqualTo("application/json");
        assertThat(service.file("v1", "scripts/check_listing.py", "https://x").contentType())
                .startsWith("text/x-python");
        assertThat(service.currentVersion()).isEqualTo("1.7.0");
    }

    @Test
    void bundledExamplesPassTheValidatorForTheirCategory() {
        ListingSpecGenerator specs = new ListingSpecGenerator();
        String example =
                new String(service.file("v1", "examples/1203.md", "https://x").content(), StandardCharsets.UTF_8);
        assertThat(example).isEqualTo(specs.example(CAT, specs.etag(CAT)));
        ValidationLookups lookups = new ValidationLookups() {
            @Override
            public Optional<ListingCatalog.Category> category(long categoryId) {
                return catalog.findCategory(categoryId);
            }

            @Override
            public String currentSpecEtag(ListingCatalog.Category category) {
                return specs.etag(category);
            }

            @Override
            public Optional<ListingCatalog.GtinMapping> productByGtin(String gtin14) {
                return Optional.empty();
            }

            @Override
            public Optional<ListingCatalog.SkuOwner> offerBySellerSku(String sellerSku) {
                return Optional.empty();
            }

            @Override
            public Optional<String> externalRefOfSku(String sellerSku) {
                return Optional.empty();
            }

            @Override
            public boolean warrantyTermsUsable(long warrantyTermsId) {
                return false;
            }

            @Override
            public ImageCheck inspectImage(ListingDocument.Image image) {
                return ImageCheck.ok(1600, 1600, 1.0);
            }
        };
        ListingValidator.Validated v =
                new ListingValidator().validate(new ListingMarkdownParser().parse(example), lookups);
        assertThat(v.issues()).isEmpty();
        // 模板不预填合规事实
        String template =
                new String(service.file("v1", "templates/1203.md", "https://x").content(), StandardCharsets.UTF_8);
        assertThat(template)
                .doesNotContain("type: NONE")
                .doesNotContain("required: false")
                .contains("# prop65:");
    }

    /** 有发布记录后：别名与固定版本都由快照下发，内容取快照而非当前代码；未发布的版本不可见（变更 iteration-5 #271）。 */
    @Test
    void publishedSnapshotIsServedInsteadOfLiveBuild() {
        ListingSkillPackService.Pack built = service.build("https://frozen.example.com");
        com.yuanyuan.common.storage.ObjectStorage storage =
                org.mockito.Mockito.mock(com.yuanyuan.common.storage.ObjectStorage.class);
        org.mockito.Mockito.when(
                        storage.get(org.mockito.ArgumentMatchers.eq("k"), org.mockito.ArgumentMatchers.anyLong()))
                .thenReturn(Optional.of(built.zip()));
        var mapper =
                org.mockito.Mockito.mock(com.yuanyuan.product.infrastructure.listing.ListingSkillReleaseMapper.class);
        var row = new com.yuanyuan.product.infrastructure.listing.ListingSkillReleaseRow();
        row.id = 7L;
        row.version = "1.4.9";
        row.status = "PUBLISHED";
        row.archiveKey = "k";
        row.archiveSha256 = built.zipSha();
        org.mockito.Mockito.when(mapper.selectList(org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(row));
        SkillReleaseCatalog releases = new SkillReleaseCatalog(mapper, storage, java.time.Clock.systemUTC());
        ListingSkillPackService withRelease = new ListingSkillPackService(catalog, "1203", releases);

        assertThat(withRelease.currentVersion()).isEqualTo("1.4.9");
        SkillFile skill = withRelease.file("v1", "SKILL.md", "https://request.example.com");
        assertThat(new String(skill.content(), StandardCharsets.UTF_8)).contains("https://frozen.example.com");
        assertThat(skill.immutable()).isFalse();
        SkillFile pinned = withRelease.file("1.4.9", "listing-skill.zip", "https://request.example.com");
        assertThat(pinned.immutable()).isTrue();
        assertThat(pinned.sha256()).isEqualTo(built.zipSha());
        assertThat(withRelease.discoveryJson("https://open.example.com"))
                .contains("\"version\": \"1.4.9\"")
                .contains("https://open.example.com/skills/listing/1.4.9/listing-skill.zip")
                .contains(built.zipSha());
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.times(2)).incrementDownloads(7L);
        // 代码当前版本还没发布：固定版本目录不存在
        assertThatThrownBy(() -> withRelease.file("1.7.0", "SKILL.md", "https://x"))
                .isInstanceOf(BizException.class);

        // 快照被改动：不下发
        row.archiveSha256 = "0".repeat(64);
        assertThatThrownBy(() -> new SkillReleaseCatalog(mapper, storage, java.time.Clock.systemUTC()).snapshot(row))
                .isInstanceOf(BizException.class);
    }

    @Test
    void examplesAreCheckedBeforeStagingAndChangelogHasThisVersion() {
        ListingSkillPackService.Pack pack = service.build("https://x");
        assertThat(service.verifyExamples(pack)).isEmpty();
        java.util.Map<String, byte[]> broken = new java.util.LinkedHashMap<>(pack.files());
        broken.put("examples/1203.md", "not a listing".getBytes(StandardCharsets.UTF_8));
        assertThat(service.verifyExamples(
                        new ListingSkillPackService.Pack(broken, pack.zip(), pack.zipSha(), pack.builtAt())))
                .isNotEmpty();
        assertThat(com.yuanyuan.product.domain.listing.SkillReleaseRules.changelogSection(
                        new String(pack.files().get("CHANGELOG.md"), StandardCharsets.UTF_8),
                        ListingSkillPackService.VERSION))
                .contains("Unknown keys inside objects");
    }

    @Test
    void emptyTemplateListStillHasReadme() {
        ListingSkillPackService none = new ListingSkillPackService(catalog, "", noReleases());
        String readme =
                new String(none.file("v1", "templates/README.md", "https://x").content(), StandardCharsets.UTF_8);
        assertThat(readme).contains("no category templates").contains("https://x/open/listing/v1/spec");
    }

    @Test
    void unknownVersionOrPath() {
        assertThatThrownBy(() -> service.file("2.0.0", "SKILL.md", "https://x")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.file("v1", "../secret", "https://x")).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> service.file("v1", "nope.md", "https://x")).isInstanceOf(BizException.class);
    }

    @Test
    void referenceDocsAreGenerated() {
        assertThat(ListingSkillPackService.issueCodesMd())
                .contains("| GTIN_CHECKSUM_INVALID | validation | ERROR |")
                .contains("| REVIEW_IP_RISK | review |");
        assertThat(service.fieldsMd())
                .contains("`variants[].gtin`")
                .contains("## Body sections")
                .contains("| `attributes` | object |")
                .contains("| `variants[].variantAttrs` | object |")
                .contains("| `categoryId` | id (string) |")
                .contains("| `compliance.hazmat` | NONE or object |")
                .contains("quoted strings")
                .contains("Capacity");
        // issue-codes.md 每行 6 列（说明中的竖线已转义）
        for (String row : ListingSkillPackService.issueCodesMd().split("\n")) {
            if (row.startsWith("|")) {
                assertThat(row.replace("\\|", "")
                                .chars()
                                .filter(ch -> ch == '|')
                                .count())
                        .as(row)
                        .isEqualTo(6);
            }
        }
        assertThat(ListingSkillPackService.issueCodesMd())
                .contains("touches the edge")
                .contains("2 cents per hour")
                .contains("Key Features outside 3-7");
    }
}
