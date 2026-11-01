package com.yuanyuan.product.application.listing;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.ListingError;
import com.yuanyuan.product.api.ListingProtocolApi.ClientType;
import com.yuanyuan.product.api.ListingProtocolApi.Issue;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionOfferView;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionStatus;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionView;
import com.yuanyuan.product.infrastructure.listing.ListingSubmissionMapper;
import com.yuanyuan.product.infrastructure.listing.ListingSubmissionOfferMapper;
import com.yuanyuan.product.infrastructure.listing.ListingSubmissionOfferRow;
import com.yuanyuan.product.infrastructure.listing.ListingSubmissionRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** 提交记录的读写与视图组装（协议子域内部共用）。状态变更一律条件更新（WHERE 当前状态 + version）。 */
@Component
class ListingSubmissions {

    private static final TypeReference<List<Issue>> ISSUES = new TypeReference<>() {};

    final ListingSubmissionMapper submissions;
    final ListingSubmissionOfferMapper offers;
    private final ListingCatalogSource catalog;
    private final JsonMapper json;
    private final Clock clock;

    ListingSubmissions(
            ListingSubmissionMapper submissions,
            ListingSubmissionOfferMapper offers,
            ListingCatalogSource catalog,
            JsonMapper json,
            Clock clock) {
        this.submissions = submissions;
        this.offers = offers;
        this.catalog = catalog;
        this.json = json;
        this.clock = clock;
    }

    LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    Instant nowInstant() {
        return clock.instant();
    }

    Optional<ListingSubmissionRow> byNo(String submissionNo) {
        if (submissionNo == null || submissionNo.length() > 32) {
            return Optional.empty();
        }
        return Optional.ofNullable(
                submissions.selectOne(new QueryWrapper<ListingSubmissionRow>().eq("submission_no", submissionNo)));
    }

    ListingSubmissionRow require(String submissionNo) {
        return byNo(submissionNo).orElseThrow(() -> new BizException(ListingError.LISTING_SUBMISSION_NOT_FOUND));
    }

    /** 商家只能看自己的提交；不属于该商家按不存在处理。 */
    ListingSubmissionRow requireOwned(long sellerId, String submissionNo) {
        ListingSubmissionRow r = require(submissionNo);
        if (r.sellerId != sellerId) {
            throw new BizException(ListingError.LISTING_SUBMISSION_NOT_FOUND);
        }
        return r;
    }

    Optional<ListingSubmissionRow> byRevision(long sellerId, String externalRef, int revision) {
        return Optional.ofNullable(submissions.selectOne(new QueryWrapper<ListingSubmissionRow>()
                .eq("seller_id", sellerId)
                .eq("external_ref", externalRef)
                .eq("revision", revision)));
    }

    /** 该 externalRef 的最新 revision；没有提交过为 0。 */
    int latestRevision(long sellerId, String externalRef) {
        ListingSubmissionRow r = submissions.selectOne(new QueryWrapper<ListingSubmissionRow>()
                .select("revision")
                .eq("seller_id", sellerId)
                .eq("external_ref", externalRef)
                .orderByDesc("revision")
                .last("LIMIT 1"));
        return r == null ? 0 : r.revision;
    }

    List<ListingSubmissionRow> inReview(long sellerId, String externalRef) {
        return submissions.selectList(new QueryWrapper<ListingSubmissionRow>()
                .eq("seller_id", sellerId)
                .eq("external_ref", externalRef)
                .eq("status", SubmissionStatus.IN_REVIEW.name()));
    }

    /** sellerSku 在本商家最近一次提交中所属的 externalRef。 */
    Optional<String> externalRefOfSku(long sellerId, String sellerSku) {
        ListingSubmissionOfferRow r = offers.selectOne(new QueryWrapper<ListingSubmissionOfferRow>()
                .eq("seller_id", sellerId)
                .eq("seller_sku", sellerSku)
                .orderByDesc("created_at")
                .last("LIMIT 1"));
        return Optional.ofNullable(r).map(x -> x.externalRef);
    }

    /**
     * 条件更新状态：WHERE status = from AND version = 当前；影响 0 行即冲突（LISTING_ILLEGAL_STATE）。
     */
    void transition(
            ListingSubmissionRow r,
            SubmissionStatus from,
            SubmissionStatus to,
            java.util.function.Consumer<UpdateWrapper<ListingSubmissionRow>> extra) {
        UpdateWrapper<ListingSubmissionRow> u = new UpdateWrapper<ListingSubmissionRow>()
                .set("status", to.name())
                .set("version", r.version + 1)
                .set("updated_at", now())
                .eq("id", r.id)
                .eq("status", from.name())
                .eq("version", r.version);
        if (extra != null) {
            extra.accept(u);
        }
        if (submissions.update(null, u) == 0) {
            throw new BizException(ListingError.LISTING_ILLEGAL_STATE);
        }
        r.status = to.name();
        r.version = r.version + 1;
    }

    String issuesJson(List<Issue> issues) {
        return json.writeValueAsString(issues);
    }

    List<Issue> issues(ListingSubmissionRow r) {
        if (r.issues == null || r.issues.isBlank()) {
            return List.of();
        }
        return json.readValue(r.issues, ISSUES);
    }

    List<ListingSubmissionOfferRow> offersOf(String submissionNo) {
        return offers.selectList(new QueryWrapper<ListingSubmissionOfferRow>()
                .eq("submission_no", submissionNo)
                .orderByAsc("id"));
    }

    SubmissionView view(ListingSubmissionRow r) {
        return views(List.of(r)).getFirst();
    }

    /** 批量组装视图（offer 状态一次取回）。 */
    List<SubmissionView> views(Collection<ListingSubmissionRow> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        List<String> nos = rows.stream().map(r -> r.submissionNo).toList();
        Map<String, List<ListingSubmissionOfferRow>> byNo = offers
                .selectList(new QueryWrapper<ListingSubmissionOfferRow>()
                        .in("submission_no", nos)
                        .orderByAsc("id"))
                .stream()
                .collect(Collectors.groupingBy(o -> o.submissionNo));
        List<Long> offerIds =
                byNo.values().stream().flatMap(List::stream).map(o -> o.offerId).toList();
        Map<Long, String> statuses = offerIds.isEmpty() ? Map.of() : catalog.offerStatuses(offerIds);
        return rows.stream()
                .map(r -> new SubmissionView(
                        r.submissionNo,
                        r.externalRef,
                        r.revision,
                        r.categoryId,
                        SubmissionStatus.valueOf(r.status),
                        Boolean.TRUE.equals(r.publishIntent),
                        ClientType.valueOf(r.clientType),
                        issues(r),
                        r.errorCount,
                        r.warningCount,
                        byNo.getOrDefault(r.submissionNo, List.of()).stream()
                                .map(o -> new SubmissionOfferView(
                                        o.sellerSku, o.offerId, o.productId, o.matchResult, statuses.get(o.offerId)))
                                .toList(),
                        r.createdAt.toInstant(ZoneOffset.UTC),
                        r.reviewedAt == null ? null : r.reviewedAt.toInstant(ZoneOffset.UTC)))
                .toList();
    }

    /** 页码分页（列表不取原文 content 列）；filter 同时用于计数与查询。 */
    com.yuanyuan.common.PageResult<SubmissionView> page(
            java.util.function.Consumer<QueryWrapper<ListingSubmissionRow>> filter,
            com.yuanyuan.common.PageQuery page) {
        QueryWrapper<ListingSubmissionRow> count = new QueryWrapper<>();
        filter.accept(count);
        long total = submissions.selectCount(count);
        QueryWrapper<ListingSubmissionRow> q = new QueryWrapper<ListingSubmissionRow>()
                .select(ListingSubmissionRow.class, f -> !f.getColumn().equals("content"));
        filter.accept(q);
        q.orderByDesc("created_at").orderByDesc("id").last("LIMIT " + page.size() + " OFFSET " + page.offset());
        return com.yuanyuan.common.PageResult.of(views(submissions.selectList(q)), total, page);
    }

    static LocalDateTime utc(Instant i) {
        return i == null ? null : LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
