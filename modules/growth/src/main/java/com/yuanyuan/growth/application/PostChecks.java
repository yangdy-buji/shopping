package com.yuanyuan.growth.application;

import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.Unusable;
import com.yuanyuan.agent.api.AssetApi.UsableResult;
import com.yuanyuan.agent.api.ContentGuardApi;
import com.yuanyuan.agent.api.ContentGuardApi.ContentCheckRequest;
import com.yuanyuan.agent.api.ContentGuardApi.ContentCheckResult;
import com.yuanyuan.agent.api.ContentGuardApi.Violation;
import com.yuanyuan.agent.api.LicenseScope;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PostAdminApi.CheckIssue;
import com.yuanyuan.growth.domain.PlatformRules;
import com.yuanyuan.growth.domain.PriceMentions;
import com.yuanyuan.growth.infrastructure.GrowthRepository.AccountRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.PostRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.VariantRow;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongFunction;
import org.springframework.stereotype.Component;

/**
 * 自动检查（引流页生成流程第 4 步；平台 SPI 计划 G2 步骤 4）：提交审核前与审核通过时各跑一次，G3 发布前再跑。
 * <ol>
 *   <li>引用商品在售、可售库存 ≥ growth.stock.min-for-post（爆款超卖护栏）；
 *   <li>每个变体：选了启用中的同平台账号；平台字数、话题标签、图片数限制；内容红线与违禁词（agent ContentGuardApi，标题与叠字一并检查）；
 *       文案里的 $ 金额等于引用商品某个在售 offer 的当前售价或划线价；素材可用于社媒（agent AssetApi.usable）。
 * </ol>
 * 问题的说明为资源 key（{@code GRW_CHECK.<code>}，内容与素材沿用 agent 的 key）；任一问题都不能提交。
 */
@Component
class PostChecks {

    /** 抛错时按这个顺序取第一类问题的错误码。 */
    private static final List<String> PRIORITY = List.of(
            "CONTENT",
            "PRICE_MISMATCH",
            "PRODUCT_NOT_ON_SALE",
            "STOCK_TOO_LOW",
            "ASSET_UNUSABLE",
            "TEXT_TOO_LONG",
            "TOO_MANY_HASHTAGS",
            "TOO_MANY_MEDIA",
            "MEDIA_REQUIRED",
            "ACCOUNT_REQUIRED");

    private final ProductFacts facts;
    private final ContentGuardApi guard;
    private final AssetApi assets;
    private final GrowthSettings settings;

    PostChecks(ProductFacts facts, ContentGuardApi guard, AssetApi assets, GrowthSettings settings) {
        this.facts = facts;
        this.guard = guard;
        this.assets = assets;
        this.settings = settings;
    }

    /**
     * 对帖子跑自动检查，返回全部问题（不抛错）：引用商品须在售（PRODUCT_NOT_ON_SALE），可售库存不低于 growth.stock.min-for-post（STOCK_TOO_LOW），标题过内容红线。
     * 每个变体：须选启用中的同平台账号（ACCOUNT_REQUIRED）；平台字数、话题标签、图片数限制；正文、话题标签行、叠字过内容红线（CONTENT）；
     * 文案里的 $ 金额须等于引用商品的某个在售价格（PRICE_MISMATCH）；素材须可用于社媒自然流量（ASSET_UNUSABLE）。
     */
    List<CheckIssue> run(PostRow post, List<VariantRow> variants, LongFunction<AccountRow> accounts) {
        List<CheckIssue> out = new ArrayList<>();
        Set<BigDecimal> allowedPrices = productIssues(out, post);
        content(out, null, post.title(), "title");
        for (VariantRow v : variants) {
            Platform p = Platform.valueOf(v.platform());
            AccountRow a = v.accountId() == null ? null : accounts.apply(v.accountId());
            if (a == null || !"ACTIVE".equals(a.status()) || !a.platform().equals(v.platform())) {
                out.add(issue("ACCOUNT_REQUIRED", v.id(), null, v.accountId(), null, -1, -1, List.of(p.name())));
            }
            List<String> tags = GrowthJson.strings(v.hashtagsJson());
            List<Long> assetIds = GrowthJson.longs(v.assetIdsJson());
            platformIssues(out, v, p, tags, assetIds);
            out.addAll(contentIssues(v.id(), v.text(), "text"));
            content(out, v.id(), PlatformRules.hashtagLine(tags), "hashtags");
            content(out, v.id(), v.overlayText(), "overlay");
            priceIssues(out, v, allowedPrices);
            assetIssues(out, v, assetIds);
        }
        return out;
    }

    /** 引用商品须在售、可售库存不低于下限；返回在售商品的全部价格（文案金额核对用）。 */
    private Set<BigDecimal> productIssues(List<CheckIssue> out, PostRow post) {
        List<Long> productIds = GrowthJson.longs(post.productIdsJson());
        Map<Long, ProductFacts.Fact> fs = facts.load(productIds);
        int minStock = settings.minStockForPost();
        Set<BigDecimal> allowedPrices = new LinkedHashSet<>();
        for (Long pid : productIds) {
            ProductFacts.Fact f = fs.get(pid);
            if (f == null || !f.onSale()) {
                out.add(issue("PRODUCT_NOT_ON_SALE", null, null, pid, null, -1, -1, List.of(String.valueOf(pid))));
                continue;
            }
            allowedPrices.addAll(f.prices());
            if (f.sellable().compareTo(BigDecimal.valueOf(minStock)) < 0) {
                out.add(issue(
                        "STOCK_TOO_LOW",
                        null,
                        null,
                        pid,
                        null,
                        -1,
                        -1,
                        List.of(
                                String.valueOf(pid),
                                f.sellable().stripTrailingZeros().toPlainString(),
                                String.valueOf(minStock))));
            }
        }
        return allowedPrices;
    }

    /** 平台字数、话题标签、图片数限制。 */
    private void platformIssues(
            List<CheckIssue> out, VariantRow v, Platform p, List<String> tags, List<Long> assetIds) {
        PlatformRules.Limits l = PlatformRules.limits(p);
        for (String code : PlatformRules.violations(p, v.text(), tags, v.linkUrl(), assetIds.size())) {
            List<String> args = switch (code) {
                case "TEXT_TOO_LONG" ->
                    List.of(
                            p.name(),
                            String.valueOf(PlatformRules.composedLength(p, v.text(), tags, v.linkUrl())),
                            String.valueOf(l.maxTextLength()));
                case "TOO_MANY_HASHTAGS" -> List.of(p.name(), String.valueOf(l.maxHashtags()));
                case "TOO_MANY_MEDIA" -> List.of(p.name(), String.valueOf(l.maxMedia()));
                default -> List.of(p.name(), String.valueOf(l.minMedia()));
            };
            out.add(issue(code, v.id(), null, null, null, -1, -1, args));
        }
    }

    /** 文案里的 $ 金额须等于引用商品的某个在售价格。 */
    private void priceIssues(List<CheckIssue> out, VariantRow v, Set<BigDecimal> allowedPrices) {
        for (PriceMentions.Mention m : PriceMentions.find(v.text())) {
            if (!PriceMentions.matchesAny(m.amount(), allowedPrices)) {
                out.add(issue(
                        "PRICE_MISMATCH",
                        v.id(),
                        null,
                        null,
                        m.matched(),
                        m.start(),
                        m.end(),
                        List.of(
                                m.matched(),
                                allowedPrices.stream()
                                        .map(b -> "$" + b.toPlainString())
                                        .toList()
                                        .toString())));
            }
        }
    }

    /** 素材须可用于社媒自然流量。 */
    private void assetIssues(List<CheckIssue> out, VariantRow v, List<Long> assetIds) {
        if (!assetIds.isEmpty()) {
            UsableResult u = assets.usable(assetIds, LicenseScope.SOCIAL_ORGANIC);
            for (Unusable x : u.unusable()) {
                out.add(new CheckIssue(
                        "ASSET_UNUSABLE",
                        v.id(),
                        x.reason(),
                        x.assetId(),
                        null,
                        -1,
                        -1,
                        x.messageKey(),
                        List.of(String.valueOf(x.assetId()))));
            }
        }
    }

    /** 一段文案的红线问题（带位置，前端高亮）。 */
    List<CheckIssue> contentIssues(Long variantId, String text, String field) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        ContentCheckResult r = guard.check(new ContentCheckRequest(text, LicenseScope.SOCIAL_ORGANIC, List.of(), "en"));
        List<CheckIssue> out = new ArrayList<>();
        for (Violation x : r.violations()) {
            out.add(new CheckIssue(
                    "CONTENT",
                    variantId,
                    x.code(),
                    null,
                    x.matched(),
                    x.start(),
                    x.end(),
                    x.messageKey(),
                    List.of(field)));
        }
        return out;
    }

    /** 标题、话题标签、叠字的红线问题（不在正文里，不标位置）。 */
    private void content(List<CheckIssue> out, Long variantId, String text, String field) {
        for (CheckIssue i : contentIssues(variantId, text, field)) {
            out.add(new CheckIssue(
                    i.code(), i.variantId(), i.detail(), null, i.matched(), -1, -1, i.messageKey(), i.args()));
        }
    }

    static CheckIssue issue(
            String code,
            Long variantId,
            String detail,
            Long refId,
            String matched,
            int start,
            int end,
            List<String> args) {
        return new CheckIssue(code, variantId, detail, refId, matched, start, end, "GRW_CHECK." + code, args);
    }

    /** 有问题时抛第一类问题的错误码，details.issues 带全部问题。 */
    static void throwIfAny(List<CheckIssue> issues) {
        if (issues.isEmpty()) {
            return;
        }
        String first = PRIORITY.stream()
                .filter(c -> issues.stream().anyMatch(i -> i.code().equals(c)))
                .findFirst()
                .orElse(issues.getFirst().code());
        GrowthError e = switch (first) {
            case "CONTENT" -> GrowthError.GRW_CONTENT_VIOLATION;
            case "PRICE_MISMATCH" -> GrowthError.GRW_PRICE_MISMATCH;
            case "PRODUCT_NOT_ON_SALE" -> GrowthError.GRW_PRODUCT_NOT_ON_SALE;
            case "STOCK_TOO_LOW" -> GrowthError.GRW_STOCK_TOO_LOW;
            case "ASSET_UNUSABLE" -> GrowthError.GRW_ASSET_UNUSABLE;
            case "ACCOUNT_REQUIRED" -> GrowthError.GRW_ACCOUNT_REQUIRED;
            default -> GrowthError.GRW_PLATFORM_LIMIT;
        };
        throw new BizException(e, MessageText.of(e), Map.of("issues", issues));
    }
}
