package com.yuanyuan.b2b.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;

/**
 * B2B 商品展示内容（后台；设计 22-B2B 贸易站 §4.1）：建、改、发布判定、发布、下架、查询。会影响站点的写操作（发布、下架、改已发布的内容）在同一事务里标记站点待发布。
 * 发布与“改已发布的内容”按提交时最新已提交的产品状态判定，不看调用方未提交的产品改动：建产品与发布不要放在同一个事务里。
 */
public interface ListingAdminApi {

    /**
     * id 为空 = 新建草稿；否则按 version 乐观锁编辑（过期 B2B_CONFLICT）。首次发布后 slug 不能改（B2B_SLUG_LOCKED）。
     * productIds 都要属于 familyId（否则 B2B_NOT_FOUND），可以为空（草稿）。已发布的内容改后不再满足发布条件时 B2B_LISTING_NOT_PUBLISHABLE（details.reasons）。
     */
    long save(SaveListingCommand cmd);

    /**
     * 同一事务里建款与产品（不建 offer）、打标签 plat.b2b、建展示草稿；requestId 幂等：重复调用返回首次建的展示内容 id。
     * listing 的 id / version / familyId / productIds 不用填。backendCategoryId 须是所选展示类目绑定的叶子类目（否则 B2B_CATEGORY_NOT_BOUND）。
     */
    long createWithProduct(CreateListingWithProductCommand cmd);

    /** 现在能不能发布，及不能发布的原因（与 publish 同一判定）。 */
    ListingPublishCheck check(long id);

    /** 发布；不满足条件 B2B_LISTING_NOT_PUBLISHABLE（details.reasons = 原因 key 列表）。已发布的不重复处理。 */
    void publish(long id, int version, long operatorId);

    /** 下架（只能下架已发布的，否则 B2B_CONFLICT）；reason 必填，最长 64。 */
    void unpublish(long id, int version, String reason, long operatorId);

    /**
     * AI 翻译草稿：把 from 语言（en / zh）的文字译成 to 语言，只回草稿，不写库、不改展示内容。草稿里只有目标语言一侧有文字（另一侧为空），
     * 列表长度与源一致，不含 moqQty。AI 关闭、超预算、不可用或输出不合规 B2B_AI_UNAVAILABLE；调用 AI 不在事务里，调用方不要包事务。
     */
    TranslateDraft translate(TranslateListingCommand cmd);

    PageResult<B2bListingView> search(B2bListingQuery query, PageQuery page);

    B2bListingView get(long id);

    record SaveListingCommand(
            Long id,
            Integer version,
            long familyId,
            List<Long> productIds,
            String refNo,
            String slug,
            long categoryId,
            int sort,
            ListingContent content,
            List<MediaItem> media,
            long operatorId) {}

    /** @param backendCategoryId 产品库的后台叶子类目；productTitleEn 用作款名与产品标题 */
    record CreateListingWithProductCommand(
            String requestId, long backendCategoryId, String productTitleEn, SaveListingCommand listing) {}

    /** @param content 表单里当前的内容（只取 from 一侧的文字）；from / to 为 en 或 zh 且不同 */
    record TranslateListingCommand(ListingContent content, String from, String to, long operatorId) {}

    /**
     * @param aiCallId AI 调用审计行 id（没有可译的文字、没有调用时为 0）
     * @param numberWarnings 译文里数字对不上原文的字段（草稿照给，由人核对）；字段键如 {@code title}、{@code highlights}、{@code specs.0.value}（行号是有文字的规格行的序号，从 0 起）
     * @param languageWarnings 看起来没有译成目标语言的字段（只有个别字段可疑时给警告；多数字段不对则整个草稿作废 B2B_AI_UNAVAILABLE）
     */
    record TranslateDraft(
            ListingContent content, long aiCallId, List<String> numberWarnings, List<String> languageWarnings) {

        public TranslateDraft {
            numberWarnings = numberWarnings == null ? List.of() : List.copyOf(numberWarnings);
            languageWarnings = languageWarnings == null ? List.of() : List.copyOf(languageWarnings);
        }
    }

    /** @param keyword 参考编号、slug、中英文标题的包含匹配 */
    record B2bListingQuery(Long categoryId, ListingStatus status, String keyword) {}

    record B2bListingView(
            long id,
            int version,
            long familyId,
            List<Long> productIds,
            String refNo,
            String slug,
            long categoryId,
            int sort,
            ListingContent content,
            List<MediaItem> media,
            ListingStatus status,
            Instant firstPublishedAt,
            String unpublishReason,
            Instant updatedAt) {}
}
