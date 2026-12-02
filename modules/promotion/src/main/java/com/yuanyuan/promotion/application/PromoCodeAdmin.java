package com.yuanyuan.promotion.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.CodeKind;
import com.yuanyuan.promotion.api.Distribution;
import com.yuanyuan.promotion.api.PromotionAdminApi.CodeBatchView;
import com.yuanyuan.promotion.api.PromotionAdminApi.GenerateCodesCommand;
import com.yuanyuan.promotion.api.PromotionAdminApi.PromoCodeView;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.infrastructure.CouponTemplateMapper;
import com.yuanyuan.promotion.infrastructure.CouponTemplateRow;
import com.yuanyuan.promotion.infrastructure.PromoCodeMapper;
import com.yuanyuan.promotion.infrastructure.PromoCodeRow;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/**
 * 优惠码运营（PromotionAdminApi 的生成、停用、列表；从 PromotionAdminService 拆出，事务边界仍在门面）：
 * 通用码须设兑换上限，带资的须设预算；一次性码批量生成，字符集去掉易混字符，撞唯一键时重抽（最多 5 次）。
 */
@Component
class PromoCodeAdmin {

    /** 一次性码字符集：去掉 0 / O / 1 / I 等易混字符。 */
    static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    static final int ONE_TIME_CODE_LENGTH = 12;
    static final int MAX_CODES_PER_BATCH = 10_000;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final CouponTemplateMapper templates;
    private final PromoCodeMapper codes;
    private final IdGenerator ids;
    private final Clock clock;

    PromoCodeAdmin(CouponTemplateMapper templates, PromoCodeMapper codes, IdGenerator ids, Clock clock) {
        this.templates = templates;
        this.codes = codes;
        this.ids = ids;
        this.clock = clock;
    }

    public CodeBatchView generateCodes(GenerateCodesCommand cmd) {
        if (cmd.batchNo() == null || cmd.batchNo().isBlank() || cmd.batchNo().length() > 32) {
            throw invalid("batchNo", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "codeBatchNoRequired"));
        }
        CouponTemplateRow t = PromotionAdminService.templateOf(templates, cmd.sellerId(), cmd.templateId());
        if (!Distribution.CODE.name().equals(t.distribution)) {
            throw invalid("templateId", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "codeTemplate"));
        }
        long existing = codes.selectCount(new QueryWrapper<PromoCodeRow>().eq("batch_no", cmd.batchNo()));
        if (existing > 0) {
            return new CodeBatchView(cmd.batchNo(), (int) existing, downloadUrl(cmd.batchNo()));
        }
        LocalDateTime now = now();
        if (cmd.kind() == CodeKind.PUBLIC) {
            String code = PromoCodeService.normalize(cmd.publicCode());
            if (!code.matches("[A-Z0-9_-]{4,32}")) {
                throw invalid("publicCode", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "codeFormat"));
            }
            if (cmd.maxRedemptions() == null || cmd.maxRedemptions() <= 0) {
                throw invalid(
                        "maxRedemptions", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "publicCodeLimit"));
            }
            if (Bearer.PLATFORM.name().equals(t.bearer)
                    && (cmd.budget() == null || !cmd.budget().isPositive())) {
                throw new BizException(PromotionError.PROMO_BUDGET_REQUIRED);
            }
            try {
                codes.insert(codeRow(t, code, CodeKind.PUBLIC, cmd, cmd.maxRedemptions(), now));
            } catch (DuplicateKeyException e) {
                throw invalid("publicCode", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "codeExists"));
            }
            return new CodeBatchView(cmd.batchNo(), 1, downloadUrl(cmd.batchNo()));
        }
        int count = cmd.count() == null ? 0 : cmd.count();
        if (count <= 0 || count > MAX_CODES_PER_BATCH) {
            throw invalid("count", MessageText.variant(PromotionError.PROMO_RULE_INVALID, "codeCount"));
        }
        Set<String> batch = new HashSet<>();
        while (batch.size() < count) {
            batch.add(randomCode());
        }
        for (String code : batch) {
            String c = code;
            for (int attempt = 0; ; attempt++) {
                try {
                    codes.insert(codeRow(t, c, CodeKind.ONE_TIME, cmd, 1, now));
                    break;
                } catch (DuplicateKeyException e) {
                    if (attempt >= 5) {
                        throw e;
                    }
                    c = randomCode();
                }
            }
        }
        return new CodeBatchView(cmd.batchNo(), count, downloadUrl(cmd.batchNo()));
    }

    private PromoCodeRow codeRow(
            CouponTemplateRow t, String code, CodeKind kind, GenerateCodesCommand cmd, int max, LocalDateTime now) {
        PromoCodeRow r = new PromoCodeRow();
        r.id = ids.nextId();
        r.templateId = t.id;
        r.sellerId = t.sellerId;
        r.code = code;
        r.kind = kind.name();
        r.batchNo = cmd.batchNo();
        r.maxRedemptions = max;
        r.redeemedCount = 0;
        r.budget = kind == CodeKind.PUBLIC ? PromoSupport.amount(cmd.budget()) : null;
        r.usedAmount = BigDecimal.ZERO;
        r.alerted = 0;
        r.status = "ACTIVE";
        r.createdBy = cmd.operatorId() == null ? 0L : cmd.operatorId();
        r.version = 0;
        r.createdAt = now;
        r.updatedAt = now;
        return r;
    }

    static String randomCode() {
        StringBuilder sb = new StringBuilder(ONE_TIME_CODE_LENGTH);
        for (int i = 0; i < ONE_TIME_CODE_LENGTH; i++) {
            sb.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
        }
        return sb.toString();
    }

    static String downloadUrl(String batchNo) {
        return "/api/admin/v1/promotion/code-batches/" + batchNo + "/codes.csv";
    }

    public void disableCode(Long sellerId, Long codeId, Long operatorId) {
        PromoCodeRow r = codeId == null ? null : codes.selectById(codeId);
        if (r == null || (sellerId != null && !sellerId.equals(r.sellerId))) {
            throw new BizException(
                    PromotionError.PROMO_CODE_INVALID,
                    MessageText.variant(PromotionError.PROMO_CODE_INVALID, "notFound"));
        }
        codes.disable(codeId, now());
    }

    public PageResult<PromoCodeView> listCodes(Long sellerId, Long templateId, PageQuery page) {
        QueryWrapper<PromoCodeRow> w = new QueryWrapper<PromoCodeRow>()
                .eq(sellerId != null, "seller_id", sellerId)
                .eq(templateId != null, "template_id", templateId);
        long total = codes.selectCount(w);
        List<PromoCodeView> items =
                codes.selectList(w.orderByDesc("id").last("LIMIT " + page.size() + " OFFSET " + page.offset())).stream()
                        .map(r -> new PromoCodeView(
                                r.id,
                                r.templateId,
                                r.code,
                                CodeKind.valueOf(r.kind),
                                r.batchNo,
                                r.maxRedemptions,
                                r.redeemedCount,
                                PromoSupport.money(r.budget, SiteContext.currencyCode()),
                                PromoSupport.money(r.usedAmount, SiteContext.currencyCode()),
                                r.status))
                        .toList();
        return PageResult.of(items, total, page);
    }

    public List<String> listBatchCodes(Long sellerId, String batchNo) {
        return codes
                .selectList(new QueryWrapper<PromoCodeRow>()
                        .select("code")
                        .eq("batch_no", batchNo)
                        .eq(sellerId != null, "seller_id", sellerId)
                        .orderByAsc("id")
                        .last("LIMIT " + MAX_CODES_PER_BATCH))
                .stream()
                .map(r -> r.code)
                .toList();
    }

    private static BizException invalid(String field, MessageText message) {
        return new BizException(PromotionError.PROMO_RULE_INVALID, message, Map.of("field", field));
    }

    private LocalDateTime now() {
        return PromoSupport.ldt(clock.instant());
    }
}
