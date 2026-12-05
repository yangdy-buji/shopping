package com.yuanyuan.web.admin.b2b;

import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BilingualList;
import com.yuanyuan.b2b.api.CategoryAdminApi.B2bCategoryView;
import com.yuanyuan.b2b.api.KbAdminApi.KbArticleView;
import com.yuanyuan.b2b.api.KbAdminApi.KbVersionView;
import com.yuanyuan.b2b.api.KbCategory;
import com.yuanyuan.b2b.api.ListingAdminApi.B2bListingView;
import com.yuanyuan.b2b.api.ListingContent;
import com.yuanyuan.b2b.api.ListingTextLimits;
import com.yuanyuan.b2b.api.MediaItem;
import com.yuanyuan.b2b.api.PublishFailCode;
import com.yuanyuan.b2b.api.PublishRunStatus;
import com.yuanyuan.b2b.api.PublishTrigger;
import com.yuanyuan.b2b.api.SitePublishApi.PublishRunView;
import com.yuanyuan.b2b.api.SitePublishApi.PublishStatusView;
import com.yuanyuan.b2b.api.SpecRow;
import com.yuanyuan.b2b.api.VariantItem;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.function.UnaryOperator;

/** B2B 后台接口的请求与响应（id 一律字符串；类名以 B2b 开头，避免与其他模块的 OpenAPI schema 重名）。 */
final class B2bDtos {

    private B2bDtos() {}

    // ------------------------------------------------------------ 通用

    record B2bBilingual(String en, String zh) {
        static B2bBilingual of(Bilingual b) {
            return b == null ? new B2bBilingual("", "") : new B2bBilingual(b.en(), b.zh());
        }

        Bilingual toApi() {
            return new Bilingual(en, zh);
        }
    }

    record B2bBilingualList(List<String> en, List<String> zh) {
        static B2bBilingualList of(BilingualList l) {
            return new B2bBilingualList(l.en(), l.zh());
        }

        BilingualList toApi() {
            return new BilingualList(en, zh);
        }
    }

    record B2bReason(String key, String text) {}

    // ------------------------------------------------------------ 类目

    record B2bCategory(
            String id,
            int version,
            String slug,
            B2bBilingual name,
            B2bBilingual intro,
            String coverKey,
            String coverUrl,
            B2bBilingual coverAlt,
            int sort,
            boolean enabled,
            List<String> categoryIds,
            Instant updatedAt) {
        /** @param urls 对象 key → 展示用公开地址（私有或空 key 返回 null）；只在读侧用，请求体不收地址 */
        static B2bCategory of(B2bCategoryView v, UnaryOperator<String> urls) {
            return new B2bCategory(
                    String.valueOf(v.id()),
                    v.version(),
                    v.slug(),
                    B2bBilingual.of(v.name()),
                    B2bBilingual.of(v.intro()),
                    v.coverKey(),
                    urls.apply(v.coverKey()),
                    B2bBilingual.of(v.coverAlt()),
                    v.sort(),
                    v.enabled(),
                    B2bAdminSupport.strs(v.categoryIds()),
                    v.updatedAt());
        }
    }

    /** 新建不带 version，编辑必带。 */
    record B2bCategorySaveRequest(
            Integer version,
            @NotBlank @Size(max = 64) String slug,
            @NotNull @B2bText(max = 80) B2bBilingual name,
            @B2bText(max = 300) B2bBilingual intro,
            @Size(max = 255) String coverKey,
            @B2bText(max = 255) B2bBilingual coverAlt,
            int sort,
            @Size(max = 50) List<@NotBlank @Size(max = 20) String> categoryIds) {}

    record B2bCategoryEnabledRequest(
            @NotNull Boolean enabled, @NotNull Integer version) {}

    // ------------------------------------------------------------ 展示内容

    record B2bSpecRow(
            @NotNull @B2bText(max = ListingTextLimits.LIST_ITEM)
            B2bBilingual name,

            @NotNull @B2bText(max = ListingTextLimits.LIST_ITEM)
            B2bBilingual value) {
        static B2bSpecRow of(SpecRow r) {
            return new B2bSpecRow(B2bBilingual.of(r.name()), B2bBilingual.of(r.value()));
        }

        SpecRow toApi() {
            return new SpecRow(name == null ? null : name.toApi(), value == null ? null : value.toApi());
        }
    }

    record B2bMedia(
            @NotBlank @Size(max = 255) String objectKey,
            @B2bText(max = 255) B2bBilingual alt) {
        static B2bMedia of(MediaItem m) {
            return new B2bMedia(m.objectKey(), B2bBilingual.of(m.alt()));
        }

        MediaItem toApi() {
            return new MediaItem(objectKey, alt == null ? null : alt.toApi());
        }
    }

    /** 可选款式（b2b-#44）：productId 须是本商品关联的产品；code 是 8–14 位条码或空；imageKey 是已上传图片的对象键或空。 */
    record B2bVariant(
            Long productId,

            @NotNull @B2bText(max = ListingTextLimits.LIST_ITEM)
            B2bBilingual name,

            @Size(max = 14) String code,
            @Size(max = 255) String imageKey) {
        static B2bVariant of(VariantItem v) {
            return new B2bVariant(v.productId(), B2bBilingual.of(v.name()), v.code(), v.imageKey());
        }

        VariantItem toApi() {
            return new VariantItem(productId, name == null ? null : name.toApi(), code, imageKey);
        }
    }

    /** 长度上限：标题 120、短描述 240、描述 4000；列表每种语言最多 12 条、每条 160；规格最多 30 行。 */
    record B2bListingContent(
            @B2bText(max = ListingTextLimits.TITLE) B2bBilingual title,
            @B2bText(max = ListingTextLimits.SHORT) B2bBilingual shortText,
            @B2bText(max = ListingTextLimits.DESCRIPTION) B2bBilingual description,
            @B2bText(max = ListingTextLimits.BADGE) B2bBilingual badge,

            @B2bTextList(items = ListingTextLimits.LIST_ITEMS, max = ListingTextLimits.LIST_ITEM)
            B2bBilingualList highlights,

            @B2bTextList(items = ListingTextLimits.LIST_ITEMS, max = ListingTextLimits.LIST_ITEM)
            B2bBilingualList tags,

            @B2bText(max = ListingTextLimits.USE_CASES) B2bBilingual useCases,
            @Size(max = ListingTextLimits.SPEC_ROWS) List<@Valid @NotNull B2bSpecRow> specs,
            @B2bText(max = ListingTextLimits.CUSTOMIZATION) B2bBilingual customization,

            @B2bTextList(items = ListingTextLimits.LIST_ITEMS, max = ListingTextLimits.LIST_ITEM)
            B2bBilingualList customOptions,

            @B2bTextList(items = ListingTextLimits.LIST_ITEMS, max = ListingTextLimits.LIST_ITEM)
            B2bBilingualList packaging,

            @B2bText(max = ListingTextLimits.MOQ) B2bBilingual moq,
            @B2bText(max = ListingTextLimits.SAMPLE) B2bBilingual sample,
            @B2bText(max = ListingTextLimits.LEAD_TIME) B2bBilingual leadTime,
            @B2bText(max = ListingTextLimits.DOCUMENTS) B2bBilingual documents,
            Integer moqQty,
            @B2bText(max = ListingTextLimits.INGREDIENTS) B2bBilingual ingredients,
            @Size(max = ListingTextLimits.VARIANTS) List<@Valid @NotNull B2bVariant> variants,
            @Size(max = ListingTextLimits.DETAIL_IMAGES) List<@Valid @NotNull B2bMedia> detailImages) {
        static B2bListingContent of(ListingContent c) {
            return new B2bListingContent(
                    B2bBilingual.of(c.title()),
                    B2bBilingual.of(c.shortText()),
                    B2bBilingual.of(c.description()),
                    B2bBilingual.of(c.badge()),
                    B2bBilingualList.of(c.highlights()),
                    B2bBilingualList.of(c.tags()),
                    B2bBilingual.of(c.useCases()),
                    c.specs().stream().map(B2bSpecRow::of).toList(),
                    B2bBilingual.of(c.customization()),
                    B2bBilingualList.of(c.customOptions()),
                    B2bBilingualList.of(c.packaging()),
                    B2bBilingual.of(c.moq()),
                    B2bBilingual.of(c.sample()),
                    B2bBilingual.of(c.leadTime()),
                    B2bBilingual.of(c.documents()),
                    c.moqQty(),
                    B2bBilingual.of(c.ingredients()),
                    c.variants().stream().map(B2bVariant::of).toList(),
                    c.detailImages().stream().map(B2bMedia::of).toList());
        }

        ListingContent toApi() {
            return new ListingContent(
                    bi(title),
                    bi(shortText),
                    bi(description),
                    bi(badge),
                    list(highlights),
                    list(tags),
                    bi(useCases),
                    specs == null ? null : specs.stream().map(B2bSpecRow::toApi).toList(),
                    bi(customization),
                    list(customOptions),
                    list(packaging),
                    bi(moq),
                    bi(sample),
                    bi(leadTime),
                    bi(documents),
                    moqQty,
                    bi(ingredients),
                    variants == null
                            ? null
                            : variants.stream().map(B2bVariant::toApi).toList(),
                    detailImages == null
                            ? null
                            : detailImages.stream().map(B2bMedia::toApi).toList());
        }

        private static Bilingual bi(B2bBilingual b) {
            return b == null ? null : b.toApi();
        }

        private static BilingualList list(B2bBilingualList l) {
            return l == null ? null : l.toApi();
        }
    }

    /** 展示图的读侧：在 {@link B2bMedia} 之外带展示地址（url 只出不进）。 */
    record B2bMediaView(String objectKey, B2bBilingual alt, String url) {
        static B2bMediaView of(MediaItem m, UnaryOperator<String> urls) {
            return new B2bMediaView(m.objectKey(), B2bBilingual.of(m.alt()), urls.apply(m.objectKey()));
        }
    }

    record B2bListing(
            String id,
            int version,
            String familyId,
            List<String> productIds,
            String refNo,
            String slug,
            String categoryId,
            int sort,
            B2bListingContent content,
            List<B2bMediaView> media,
            String status,
            Instant firstPublishedAt,
            String unpublishReason,
            Instant updatedAt,
            /** 可选款式图与详情图的对象键 → 预览地址（b2b-#44）。 */
            java.util.Map<String, String> contentImageUrls) {
        static B2bListing of(B2bListingView v, UnaryOperator<String> urls) {
            java.util.Map<String, String> contentUrls = new java.util.LinkedHashMap<>();
            v.content().variants().stream()
                    .map(VariantItem::imageKey)
                    .filter(k -> !k.isEmpty())
                    .forEach(k -> contentUrls.putIfAbsent(k, urls.apply(k)));
            v.content().detailImages().forEach(m -> contentUrls.putIfAbsent(m.objectKey(), urls.apply(m.objectKey())));
            return new B2bListing(
                    String.valueOf(v.id()),
                    v.version(),
                    String.valueOf(v.familyId()),
                    B2bAdminSupport.strs(v.productIds()),
                    v.refNo(),
                    v.slug(),
                    String.valueOf(v.categoryId()),
                    v.sort(),
                    B2bListingContent.of(v.content()),
                    v.media().stream().map(m -> B2bMediaView.of(m, urls)).toList(),
                    v.status().name(),
                    v.firstPublishedAt(),
                    v.unpublishReason(),
                    v.updatedAt(),
                    contentUrls);
        }
    }

    /** 新建不带 version，编辑必带；familyId 与 productIds 在“同时建产品”时不用填。展示图最多 8 张（发布时至少 1 张）。 */
    record B2bListingSaveRequest(
            Integer version,
            @Size(max = 20) String familyId,
            @Size(max = 50) List<@NotBlank @Size(max = 20) String> productIds,
            @NotBlank @Size(max = 32) String refNo,
            @NotBlank @Size(max = 80) String slug,
            @NotBlank @Size(max = 20) String categoryId,
            int sort,
            @NotNull @Valid B2bListingContent content,
            @Size(max = 8) List<@Valid @NotNull B2bMedia> media) {}

    record B2bListingWithProductRequest(
            @NotBlank @Size(max = 60) String requestId,
            @NotBlank @Size(max = 20) String backendCategoryId,
            @NotBlank @Size(max = 255) String productTitleEn,
            @NotNull @Valid B2bListingSaveRequest listing) {}

    record B2bListingPublishRequest(@NotNull Integer version) {}

    record B2bListingUnpublishRequest(
            @NotNull Integer version,
            @NotBlank @Size(max = 64) String reason) {}

    record B2bListingCheck(boolean ok, List<B2bReason> reasons) {}

    /** 表单当前的内容（只取 from 一侧的文字）；from / to 为 en 或 zh 且不同。 */
    record B2bListingTranslateRequest(
            @NotNull @Valid B2bListingContent content,
            @NotBlank @Pattern(regexp = "en|zh") String from,
            @NotBlank @Pattern(regexp = "en|zh") String to) {}

    /** 翻译草稿：只有目标语言一侧有文字（另一侧为空），列表长度与源一致；不写库，由人确认后走保存。aiCallId 为审计行，没有调用时为 "0"。 */
    record B2bListingTranslation(
            B2bListingContent content, String aiCallId, List<String> numberWarnings, List<String> languageWarnings) {}

    // ------------------------------------------------------------ 知识库

    record B2bKbVersion(
            String id, int versionNo, B2bBilingual title, B2bBilingual body, String status, Instant publishedAt) {
        static B2bKbVersion of(KbVersionView v) {
            return v == null
                    ? null
                    : new B2bKbVersion(
                            String.valueOf(v.id()),
                            v.versionNo(),
                            B2bBilingual.of(v.title()),
                            B2bBilingual.of(v.body()),
                            v.status(),
                            v.publishedAt());
        }
    }

    record B2bKbArticle(
            String id,
            String code,
            KbCategory category,
            int sort,
            boolean enabled,
            int version,
            B2bKbVersion published,
            B2bKbVersion latest) {
        static B2bKbArticle of(KbArticleView v) {
            return new B2bKbArticle(
                    String.valueOf(v.id()),
                    v.code(),
                    v.category(),
                    v.sort(),
                    v.enabled(),
                    v.version(),
                    B2bKbVersion.of(v.published()),
                    B2bKbVersion.of(v.latest()));
        }
    }

    /** 新建（POST）与改草稿（PUT）共用；标题每种语言 ≤200、正文 ≤8000。 */
    record B2bKbSaveRequest(
            @NotBlank @Size(max = 64) String code,
            @NotNull KbCategory category,
            int sort,
            @NotNull @B2bText(max = 200) B2bBilingual title,
            @NotNull @B2bText(max = 8000) B2bBilingual body) {}

    record B2bKbEnabledRequest(@NotNull Boolean enabled) {}

    // ------------------------------------------------------------ 图片

    record B2bUploadRequest(
            @NotBlank @Size(max = 255) String fileName,
            @NotBlank @Size(max = 64) String contentType,
            long sizeBytes) {}

    // ------------------------------------------------------------ 站点发布

    /** 发布或回滚已登记，id 为发布记录。 */
    record B2bPublishRequested(String runId) {}

    record B2bRollbackRequest(
            @NotBlank @Pattern(regexp = "[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}")
            String catalogVersion) {}

    record B2bPublishRun(
            String id,
            String catalogVersion,
            String contentSha256,
            PublishRunStatus status,
            PublishTrigger trigger,
            String triggerBy,
            Instant requestedAt,
            Instant buildingAt,
            Instant liveAt,
            PublishFailCode failCode,
            String failDetail) {
        static B2bPublishRun of(PublishRunView v) {
            return v == null
                    ? null
                    : new B2bPublishRun(
                            String.valueOf(v.id()),
                            v.catalogVersion(),
                            v.contentSha256(),
                            v.status(),
                            v.trigger(),
                            v.triggerBy() == null ? null : String.valueOf(v.triggerBy()),
                            v.requestedAt(),
                            v.buildingAt(),
                            v.liveAt(),
                            v.failCode(),
                            v.failDetail());
        }
    }

    record B2bPublishStatus(
            boolean enabled,
            boolean configured,
            boolean dirty,
            Instant dirtySince,
            B2bPublishRun current,
            B2bPublishRun last,
            String liveVersion,
            boolean forced,
            boolean rolledBack,
            boolean rolledBackHashUnknown) {
        static B2bPublishStatus of(PublishStatusView v) {
            return new B2bPublishStatus(
                    v.enabled(),
                    v.configured(),
                    v.dirty(),
                    v.dirtySince(),
                    B2bPublishRun.of(v.current()),
                    B2bPublishRun.of(v.last()),
                    v.liveVersion(),
                    v.forced(),
                    v.rolledBack(),
                    v.rolledBackHashUnknown());
        }
    }
}
