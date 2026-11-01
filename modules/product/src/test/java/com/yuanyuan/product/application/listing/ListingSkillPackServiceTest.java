package com.yuanyuan.product.application.listing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.ListingSkillPackApi.SkillFile;
import com.yuanyuan.product.domain.listing.ListingCatalog;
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

    final ListingSkillPackService service = new ListingSkillPackService(catalog, "1203, 999");

    @Test
    void filesReplaceDomainAndZipIsDeterministic() throws Exception {
        SkillFile skill = service.file("v1", "SKILL.md", "https://open.example.com");
        String text = new String(skill.content(), StandardCharsets.UTF_8);
        assertThat(text)
                .contains("https://open.example.com/open/listing/v1/spec")
                .doesNotContain("<platform-domain>");
        assertThat(skill.contentType()).startsWith("text/markdown");

        SkillFile zip = service.file("1.0.0", "listing-skill.zip", "https://open.example.com");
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
                        "listing-skill/examples/keyboard.md",
                        "listing-skill/scripts/check_listing.py",
                        "listing-skill/templates/1203.md");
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
        assertThat(service.currentVersion()).isEqualTo("1.0.0");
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
        assertThat(service.fieldsMd()).contains("`variants[].gtin`").contains("## Body sections");
    }
}
