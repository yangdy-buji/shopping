package com.yuanyuan.growth.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.growth.api.ChannelCouponApi;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PostStatus;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.CampaignRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.PostRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.VariantRow;
import com.yuanyuan.growth.infrastructure.LinkageRepository;
import com.yuanyuan.growth.infrastructure.LinkageRepository.CouponRow;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.CodeKind;
import com.yuanyuan.promotion.api.Distribution;
import com.yuanyuan.promotion.api.PromotionAdminApi;
import com.yuanyuan.promotion.api.PromotionAdminApi.CouponTemplateView;
import com.yuanyuan.promotion.api.PromotionAdminApi.GenerateCodesCommand;
import com.yuanyuan.promotion.api.PromotionAdminApi.PromoCodeView;
import com.yuanyuan.promotion.api.PromotionAdminApi.PromotionStatsView;
import com.yuanyuan.promotion.api.PromotionAdminApi.StatsQuery;
import com.yuanyuan.promotion.api.TemplateStatus;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 渠道券码（平台 SPI 计划 G4 步骤 4；评审页 B13；引流页「避坑 → 优惠券被滥用」）。每个变体一个公开码（自营 sellerId = 1），批次号
 * {@code grw-<变体 id 的 base36>}（promotion 的批次号最长 32 位，卡里的 grw-活动-变体 放不下）作发码幂等键；生成后用批次号回读真正的码
 * （批次已存在时 promotion 返回旧批次，码以库里为准），再按模板取码 id 存下，报表经 {@code stats(PROMO_CODE, 码 id)} 取兑换与使用次数。
 * promotion 不改：表里没有渠道字段，渠道 / 帖子与码的对应由 {@code grw_channel_coupon} 存。
 */
@Service
class ChannelCouponService implements ChannelCouponApi {

    private static final Logger log = LoggerFactory.getLogger(ChannelCouponService.class);

    static final long SELLER_ID = 1L;
    static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    static final int RANDOM_LENGTH = 6;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final GrowthRepository growth;
    private final LinkageRepository repo;
    private final PromotionAdminApi promotion;
    private final PostChecks checks;
    private final GrowthSettings settings;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final Clock clock;

    ChannelCouponService(
            GrowthRepository growth,
            LinkageRepository repo,
            PromotionAdminApi promotion,
            PostChecks checks,
            GrowthSettings settings,
            IdGenerator ids,
            TransactionTemplate tx,
            Clock clock) {
        this.growth = growth;
        this.repo = repo;
        this.promotion = promotion;
        this.checks = checks;
        this.settings = settings;
        this.ids = ids;
        this.tx = tx;
        this.clock = clock;
    }

    /**
     * 为草稿帖子的每个变体发渠道券码：开关 growth.channel-coupon 关闭抛 GRW_COUPON_DISABLED，版本不符 GRW_VERSION_CONFLICT，
     * 不是草稿 GRW_POST_STATE。
     * 券模板取命令指定或活动的 couponRuleId，须为 CODE 发放、每人限 1 次、ACTIVE，否则 GRW_COUPON_TEMPLATE_INVALID；平台承担时每码预算取活动预算，
     * 未设用 growth.coupon.budget。
     * 已有码的变体跳过，其余按批次号 grw-<变体 id base36> 幂等经营销中心生成；再锁帖子复核版本与状态，写 grw_channel_coupon（并发重复以库里为准），
     * 文案里没有码的追加 "Use code … at checkout."、重记内容检查并更新帖子版本。
     */
    @Override
    public List<ChannelCouponView> issueForPost(IssueCouponCommand cmd) {
        PostRow post = requireDraftPost(cmd);
        CouponSource src = couponSource(cmd, post);
        CampaignRow campaign = src.campaign();
        Long templateId = src.templateId();
        Money budget = src.budget();
        Map<Long, CouponRow> existing = new HashMap<>();
        repo.couponsOfPost(post.id()).forEach(c -> existing.put(c.variantId(), c));
        List<VariantRow> variants = growth.variantsOf(post.id());
        Map<Long, CouponRow> created = new HashMap<>();
        for (VariantRow v : variants) {
            if (existing.containsKey(v.id())) {
                continue;
            }
            created.put(v.id(), generate(post, campaign, v, templateId, budget, cmd.operatorId()));
        }
        saveCoupons(cmd, post, variants, created);
        log.info("帖子 {} 的渠道券码已就绪（新生成 {} 个，模板 {}）", post.id(), created.size(), templateId);
        return ofPost(post.id());
    }

    /** 前置校验：开关打开、帖子存在、版本相符且仍是草稿。 */
    private PostRow requireDraftPost(IssueCouponCommand cmd) {
        settings.requireEnabled();
        if (!settings.channelCouponEnabled()) {
            throw new BizException(GrowthError.GRW_COUPON_DISABLED);
        }
        PostRow post =
                growth.findPost(cmd.postId()).orElseThrow(() -> new BizException(GrowthError.GRW_POST_NOT_FOUND));
        if (post.version() != cmd.expectedVersion()) {
            throw new BizException(GrowthError.GRW_VERSION_CONFLICT);
        }
        // 码写进文案：审核前生成（审核通过后再改文案会回到草稿，见 G2 #715）
        if (PostStatus.valueOf(post.status()) != PostStatus.DRAFT) {
            throw new BizException(GrowthError.GRW_POST_STATE);
        }
        return post;
    }

    /** 发码依据：帖子所属活动、券模板 id 与平台承担时的每码预算。 */
    private record CouponSource(CampaignRow campaign, Long templateId, Money budget) {}

    /** 取券模板并校验（CODE 发放、每人限 1 次、ACTIVE），平台承担时定每码预算（活动预算优先，否则 growth.coupon.budget）。 */
    private CouponSource couponSource(IssueCouponCommand cmd, PostRow post) {
        CampaignRow campaign = post.campaignId() == null
                ? null
                : growth.findCampaign(post.campaignId()).orElse(null);
        Long templateId =
                cmd.templateId() != null ? cmd.templateId() : campaign == null ? null : campaign.couponRuleId();
        if (templateId == null) {
            throw new BizException(GrowthError.GRW_COUPON_TEMPLATE_INVALID);
        }
        CouponTemplateView t;
        try {
            t = promotion.getTemplate(SELLER_ID, templateId);
        } catch (BizException e) {
            throw new BizException(GrowthError.GRW_COUPON_TEMPLATE_INVALID);
        }
        if (t == null
                || t.distribution() != Distribution.CODE
                || t.perUserLimit() != 1
                || t.status() != TemplateStatus.ACTIVE) {
            throw new BizException(GrowthError.GRW_COUPON_TEMPLATE_INVALID);
        }
        Money budget = null;
        if (t.bearer() == Bearer.PLATFORM) {
            budget = campaign != null
                            && campaign.budget() != null
                            && campaign.budget().signum() > 0
                    ? Money.of(campaign.budget().toPlainString(), SiteContext.currency())
                    : Money.of(settings.couponBudget().toPlainString(), SiteContext.currency());
        }
        return new CouponSource(campaign, templateId, budget);
    }

    /** 锁帖子复核版本与状态，写入新生成的码（并发重复以库里为准），文案里没有码的追加并在有改动时更新帖子版本。 */
    private void saveCoupons(
            IssueCouponCommand cmd, PostRow post, List<VariantRow> variants, Map<Long, CouponRow> created) {
        tx.executeWithoutResult(s -> {
            PostRow locked = growth.findPostForUpdate(post.id())
                    .orElseThrow(() -> new BizException(GrowthError.GRW_POST_NOT_FOUND));
            if (locked.version() != cmd.expectedVersion()) {
                throw new BizException(GrowthError.GRW_VERSION_CONFLICT);
            }
            if (PostStatus.valueOf(locked.status()) != PostStatus.DRAFT) {
                throw new BizException(GrowthError.GRW_POST_STATE);
            }
            LocalDateTime now = now();
            boolean changed = false;
            for (VariantRow v : variants) {
                CouponRow c = created.get(v.id());
                if (c != null && repo.insertCoupon(c) == 0) {
                    c = null; // 并发：另一请求先写了，以库里那条为准
                }
                CouponRow mine = c != null
                        ? c
                        : repo.couponsOfVariants(List.of(v.id())).stream()
                                .findFirst()
                                .orElse(null);
                if (mine == null) {
                    continue;
                }
                if (appendCode(v, mine, now)) {
                    changed = true;
                }
            }
            if (changed) {
                growth.touchPost(locked.id(), locked.version(), now);
            }
        });
    }

    /** 文案里还没有码时追加 "Use code … at checkout." 并重记内容检查；有改动返回 true。 */
    private boolean appendCode(VariantRow v, CouponRow mine, LocalDateTime now) {
        String text = v.text() == null ? "" : v.text().strip();
        if (!text.contains(mine.code())) {
            String next = (text.isEmpty() ? "" : text + "\n\n") + "Use code " + mine.code() + " at checkout.";
            growth.updateVariant(
                    v.id(),
                    v.accountId(),
                    next,
                    v.hashtagsJson(),
                    v.assetIdsJson(),
                    v.overlayText(),
                    v.scheduledAt(),
                    GrowthJson.write(checks.contentIssues(v.id(), next, "text")),
                    now);
            return true;
        }
        return false;
    }

    /** 经营销中心生成一个公开码（批次号幂等），回读码与码 id。 */
    private CouponRow generate(
            PostRow post, CampaignRow campaign, VariantRow v, long templateId, Money budget, long operatorId) {
        String batchNo = batchNo(v.id());
        List<String> codes = promotion.listBatchCodes(SELLER_ID, batchNo);
        for (int attempt = 0; codes.isEmpty(); attempt++) {
            if (attempt > 3) {
                throw new IllegalStateException("promotion did not return the code of batch " + batchNo);
            }
            try {
                promotion.generateCodes(new GenerateCodesCommand(
                        batchNo,
                        SELLER_ID,
                        templateId,
                        CodeKind.PUBLIC,
                        settings.couponPrefix() + randomPart(),
                        1,
                        settings.couponMaxRedemptions(),
                        budget,
                        operatorId));
            } catch (BizException e) {
                // 随机码与已有码重复（PROMO_RULE_INVALID codeExists）时换一个；其余错误照抛
                if (attempt >= 3 || !"PROMO_RULE_INVALID".equals(e.code())) {
                    throw e;
                }
            }
            codes = promotion.listBatchCodes(SELLER_ID, batchNo);
        }
        String code = codes.getFirst();
        return new CouponRow(
                ids.nextId(),
                v.id(),
                post.id(),
                campaign == null ? null : campaign.id(),
                templateId,
                codeId(templateId, code),
                code,
                batchNo,
                operatorId,
                now());
    }

    /** 码 id：在模板的码里找（新码在第一页，按 id 倒序）。 */
    private Long codeId(long templateId, String code) {
        for (int page = 1; page <= 5; page++) {
            List<PromoCodeView> items = promotion
                    .listCodes(SELLER_ID, templateId, new PageQuery(page, PageQuery.MAX_SIZE))
                    .items();
            for (PromoCodeView c : items) {
                if (code.equals(c.code())) {
                    return c.id();
                }
            }
            if (items.size() < PageQuery.MAX_SIZE) {
                break;
            }
        }
        return null;
    }

    @Override
    public List<ChannelCouponView> ofPost(long postId) {
        Map<Long, VariantRow> variants = new HashMap<>();
        growth.variantsOf(postId).forEach(v -> variants.put(v.id(), v));
        List<ChannelCouponView> out = new ArrayList<>();
        for (CouponRow c : repo.couponsOfPost(postId)) {
            VariantRow v = variants.get(c.variantId());
            Usage u = usage(c);
            out.add(new ChannelCouponView(
                    c.variantId(),
                    v == null ? null : Platform.parse(v.platform()),
                    c.templateId(),
                    c.code(),
                    c.batchNo(),
                    settings.couponMaxRedemptions(),
                    u.redemptions(),
                    u.ordersUsed()));
        }
        return out;
    }

    record Usage(long redemptions, long ordersUsed) {}

    /** 码的兑换次数与使用的父单数（营销统计；查询失败按 0）。 */
    Usage usage(CouponRow c) {
        if (c.codeId() == null) {
            return new Usage(0, 0);
        }
        try {
            PromotionStatsView s = promotion.stats(new StatsQuery(SELLER_ID, "PROMO_CODE", c.codeId(), null, null));
            return new Usage(s.issued(), s.ordersUsed());
        } catch (RuntimeException e) {
            log.warn("渠道券码 {} 的统计查询失败：{}", c.code(), e.toString());
            return new Usage(0, 0);
        }
    }

    static String batchNo(long variantId) {
        return "grw-" + Long.toString(variantId, 36);
    }

    static String randomPart() {
        StringBuilder sb = new StringBuilder(RANDOM_LENGTH);
        for (int i = 0; i < RANDOM_LENGTH; i++) {
            sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
