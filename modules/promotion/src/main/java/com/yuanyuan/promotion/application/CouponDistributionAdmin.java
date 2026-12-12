package com.yuanyuan.promotion.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.promotion.api.BuyerCouponApi;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponSource;
import com.yuanyuan.promotion.api.PromotionAdminApi.CompensationCouponCommand;
import com.yuanyuan.promotion.api.PromotionAdminApi.IssueBatchView;
import com.yuanyuan.promotion.api.PromotionAdminApi.IssueCommand;
import com.yuanyuan.promotion.api.PromotionAdminApi.IssueTarget;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.api.TemplateStatus;
import com.yuanyuan.promotion.domain.BuyerIdCsv;
import com.yuanyuan.promotion.infrastructure.CouponIssueBatchMapper;
import com.yuanyuan.promotion.infrastructure.CouponIssueBatchRow;
import com.yuanyuan.promotion.infrastructure.CouponMapper;
import com.yuanyuan.promotion.infrastructure.CouponRow;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/**
 * 发券与券管理（PromotionAdminApi 的发券批次、赔付券、作废、券列表；从 PromotionAdminService 拆出，事务边界仍在门面）：
 * 名单批次异步执行（IssueBatchJob），客服单张补发同步执行；赔付券幂等键 COMP:{赔付单号}，不传模板即默认赔付券模板，不占营销预算。
 */
@Component
class CouponDistributionAdmin {

    static final long DEFAULT_COMPENSATION_TEMPLATE = 1L;
    static final int MAX_LIST_ISSUE = 10_000;

    private final CouponTemplateMapper templates;
    private final CouponMapper coupons;
    private final CouponIssueBatchMapper batches;
    private final CouponIssuer issuer;
    private final IssueBatchRunner runner;
    private final BuyerCouponService buyerCoupons;
    private final ObjectProvider<ObjectStorage> storage;
    private final Clock clock;

    CouponDistributionAdmin(
            CouponTemplateMapper templates,
            CouponMapper coupons,
            CouponIssueBatchMapper batches,
            CouponIssuer issuer,
            IssueBatchRunner runner,
            BuyerCouponService buyerCoupons,
            ObjectProvider<ObjectStorage> storage,
            Clock clock) {
        this.templates = templates;
        this.coupons = coupons;
        this.batches = batches;
        this.issuer = issuer;
        this.runner = runner;
        this.buyerCoupons = buyerCoupons;
        this.storage = storage;
        this.clock = clock;
    }

    /**
     * 后台定向发券（按批次号幂等，重放返回原批次）：模板须启用且不是赔付券；对象为买家名单（去重）、单个买家（可带客服单号）或上传文件，
     * 人群包暂不支持；人数 1–MAX_LIST_ISSUE。登记待执行的批次，单个买家的补发同步执行，其余由批次任务发放。返回批次状态。
     */
    public IssueBatchView issue(IssueCommand cmd) {
        if (cmd.batchNo() == null || cmd.batchNo().isBlank() || cmd.batchNo().length() > 64) {
            throw invalid("batchNo", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "batchNoRequired"));
        }
        CouponIssueBatchRow existing = batches.selectById(cmd.batchNo());
        if (existing != null) {
            return batchView(existing);
        }
        CouponTemplateRow t = PromotionAdminService.templateOf(templates, cmd.sellerId(), cmd.templateId());
        if (!TemplateStatus.ACTIVE.name().equals(t.status)
                || CouponPurpose.COMPENSATION.name().equals(t.purpose)) {
            throw new BizException(
                    PromotionError.PROMO_NOT_CLAIMABLE,
                    MessageText.variant(PromotionError.PROMO_NOT_CLAIMABLE, "inactiveTemplate"));
        }
        List<Long> buyers;
        String targetType;
        String caseNo = null;
        switch (cmd.target()) {
            case IssueTarget.BuyerList l -> {
                buyers = l.buyerIds() == null
                        ? List.of()
                        : l.buyerIds().stream().distinct().toList();
                targetType = "BUYER_LIST";
            }
            case IssueTarget.Single s -> {
                buyers = s.buyerId() == null ? List.of() : List.of(s.buyerId());
                targetType = "SINGLE";
                caseNo = s.caseNo();
            }
            case IssueTarget.Segment s ->
                throw invalid("target", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "audienceSegment"));
            case IssueTarget.UploadedFile f -> {
                buyers = uploadedBuyers(f.fileKey());
                targetType = "FILE";
            }
        }
        if (buyers.isEmpty() || buyers.size() > MAX_LIST_ISSUE) {
            throw invalid("target", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "buyerIdCount"));
        }
        LocalDateTime now = now();
        CouponIssueBatchRow b = new CouponIssueBatchRow();
        b.batchNo = cmd.batchNo();
        b.sellerId = t.sellerId;
        b.templateId = t.id;
        b.targetType = targetType;
        b.buyerIds = PromoSupport.write(buyers);
        b.caseNo = caseNo;
        b.notify = cmd.notifyByEmail();
        b.planned = buyers.size();
        b.status = "PENDING";
        b.operatorId = cmd.operatorId() == null ? 0L : cmd.operatorId();
        b.createdAt = now;
        b.updatedAt = now;
        batches.insertIgnore(b);
        if ("SINGLE".equals(targetType)) {
            // 客服单张补发同步执行，结果即时可见
            runner.run(b.batchNo);
        }
        return batchView(batches.selectById(cmd.batchNo()));
    }

    /** 名单 CSV 的对象 key 前缀（web-admin 签发预签名 PUT 时使用同一前缀）。 */
    static final String FILE_PREFIX = com.yuanyuan.promotion.api.PromotionAdminApi.ISSUE_FILE_PREFIX;

    /** 上传文件最大 1 MB（1 万个买家 id 约 200 KB）。 */
    static final long MAX_FILE_BYTES = com.yuanyuan.promotion.api.PromotionAdminApi.ISSUE_FILE_MAX_BYTES;

    /** 读取并解析上传的名单 CSV（变更 iteration-4 #385）：只接受本模块约定前缀的 key，读不到或超过 1 MB 视为文件不存在。 */
    private List<Long> uploadedBuyers(String fileKey) {
        ObjectStorage s = storage.getIfAvailable();
        if (s == null || fileKey == null || !fileKey.startsWith(FILE_PREFIX) || fileKey.contains("..")) {
            throw invalid("fileKey", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "audienceFileMissing"));
        }
        byte[] content;
        try {
            content = s.get(fileKey, MAX_FILE_BYTES).orElse(null);
        } catch (RuntimeException e) {
            // 对象存储不可用：按文件不可读提示重新上传（不暴露存储细节）
            content = null;
        }
        if (content == null) {
            throw invalid("fileKey", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "audienceFileMissing"));
        }
        try {
            return BuyerIdCsv.parse(content);
        } catch (BuyerIdCsv.BadLine e) {
            throw invalid(
                    "fileKey", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "audienceFileLine", e.line()));
        }
    }

    public IssueBatchView getIssueBatch(Long sellerId, String batchNo) {
        CouponIssueBatchRow b = batches.selectById(batchNo);
        if (b == null || (sellerId != null && !sellerId.equals(b.sellerId))) {
            throw new BizException(
                    PromotionError.PROMO_TEMPLATE_NOT_FOUND,
                    MessageText.variant(PromotionError.PROMO_TEMPLATE_NOT_FOUND, "issueBatch"));
        }
        return batchView(b);
    }

    static IssueBatchView batchView(CouponIssueBatchRow b) {
        return new IssueBatchView(b.batchNo, b.planned, b.issued, b.skipped, b.status);
    }

    public BuyerCouponApi.CouponView issueCompensationCoupon(CompensationCouponCommand cmd) {
        if (cmd.compensationNo() == null || cmd.compensationNo().isBlank() || cmd.buyerId() == null) {
            throw invalid(
                    "compensationNo", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "compensationRequired"));
        }
        if (cmd.amount() == null || !cmd.amount().isPositive()) {
            throw invalid("amount", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "compensationAmount"));
        }
        String batchNo = "COMP:" + cmd.compensationNo();
        CouponRow existing = coupons.selectOne(
                new QueryWrapper<CouponRow>().eq("issue_batch_no", batchNo).eq("buyer_id", cmd.buyerId()));
        long templateId = cmd.templateId() == null ? DEFAULT_COMPENSATION_TEMPLATE : cmd.templateId();
        CouponTemplateRow t = templates.selectById(templateId);
        if (t == null || !CouponPurpose.COMPENSATION.name().equals(t.purpose)) {
            throw new BizException(
                    PromotionError.PROMO_TEMPLATE_NOT_FOUND,
                    MessageText.variant(PromotionError.PROMO_TEMPLATE_NOT_FOUND, "compensationTemplate"));
        }
        if (existing != null) {
            return buyerCoupons.view(existing, t);
        }
        int days = cmd.validDays() > 0 ? cmd.validDays() : 365;
        try {
            CouponRow c = issuer.issue(new CouponIssuer.Spec(
                    t,
                    cmd.buyerId(),
                    CouponSource.COMPENSATION,
                    null,
                    batchNo,
                    null,
                    cmd.amount().amount(),
                    days,
                    null,
                    null,
                    false,
                    true));
            return buyerCoupons.view(c, t);
        } catch (DuplicateKeyException e) {
            CouponRow again = coupons.selectOne(
                    new QueryWrapper<CouponRow>().eq("issue_batch_no", batchNo).eq("buyer_id", cmd.buyerId()));
            return buyerCoupons.view(again, t);
        }
    }

    public void voidCoupon(Long sellerId, Long couponId, String reason, Long operatorId) {
        CouponRow c = couponId == null ? null : coupons.selectById(couponId);
        if (c == null || (sellerId != null && !sellerId.equals(c.sellerId))) {
            throw new BizException(PromotionError.PROMO_COUPON_NOT_FOUND);
        }
        if ("VOIDED".equals(c.status)) {
            return;
        }
        String why = reason == null || reason.isBlank() ? "VOIDED_BY_OPS" : reason.trim();
        if (coupons.voidCoupon(couponId, why.length() > 255 ? why.substring(0, 255) : why, now()) == 0) {
            throw new BizException(PromotionError.PROMO_COUPON_STATE);
        }
    }

    public PageResult<BuyerCouponApi.CouponView> listCoupons(
            Long sellerId, Long buyerId, Long templateId, PageQuery page) {
        QueryWrapper<CouponRow> w = new QueryWrapper<CouponRow>()
                .eq(sellerId != null, "seller_id", sellerId)
                .eq(buyerId != null, "buyer_id", buyerId)
                .eq(templateId != null, "template_id", templateId);
        long total = coupons.selectCount(w);
        List<CouponRow> rows =
                coupons.selectList(w.orderByDesc("id").last("LIMIT " + page.size() + " OFFSET " + page.offset()));
        Map<Long, CouponTemplateRow> tpl = new java.util.HashMap<>();
        Set<Long> tids = rows.stream().map(r -> r.templateId).collect(Collectors.toSet());
        if (!tids.isEmpty()) {
            templates.selectByIds(tids).forEach(t -> tpl.put(t.id, t));
        }
        List<BuyerCouponApi.CouponView> items = rows.stream()
                .filter(r -> tpl.containsKey(r.templateId))
                .map(r -> buyerCoupons.view(r, tpl.get(r.templateId)))
                .toList();
        return PageResult.of(items, total, page);
    }

    static List<Long> parseBuyers(String json) {
        if (json == null) {
            return List.of();
        }
        List<Long> out = new ArrayList<>();
        for (Object o : PromoSupport.JSON.readValue(json, List.class)) {
            out.add(((Number) o).longValue());
        }
        return out;
    }

    private static BizException invalid(String field, MessageText message) {
        return new BizException(PromotionError.PROMO_RULE_INVALID, message, Map.of("field", field));
    }

    private LocalDateTime now() {
        return PromoSupport.ldt(clock.instant());
    }
}
