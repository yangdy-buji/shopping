package com.yuanyuan.selection.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.selection.api.SelectionDecisionApi.ListingContent;
import com.yuanyuan.selection.api.SelectionError;
import com.yuanyuan.selection.domain.HardFilters;
import com.yuanyuan.selection.domain.LandedCost;
import com.yuanyuan.selection.infrastructure.DecisionRepository;
import com.yuanyuan.selection.infrastructure.PipelineRepository.CandidateRow;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 「通过并上架」的护栏（平台 SPI 计划 X3；AI 自动化页「新品上架」护栏）：代码重查，不信前端。动作网关（N2）合并前由决策接口调用；N2 合并后
 * {@code listing.publish} 动作的 {@code validate} 复用同一实现，限额改由动作策略的 limits（perDay、maxStockCap）提供。
 *
 * <ul>
 *   <li>候选通过硬过滤（PASSED：品牌初筛、库存、时效、包裹尺寸、feed 必填项都已过）；
 *   <li>售价下毛利率不低于底线（{@code LandedCost.at}，成本参数取当前 sys_config）；
 *   <li>类目是启用的叶子，且不在禁选类目、受限类型、需认证范围（同硬过滤 CATEGORY_RESTRICTED）；类目要求合规申报的须确认；
 *   <li>上架内容齐全（标题、3–7 条卖点、描述、至少一张图且只用货源图片）；
 *   <li>库存上限 1 到 {@code selection.listing.max-stock-cap}；当日已上架数小于 {@code selection.listing.per-day}。
 * </ul>
 */
@Component
public class ListingGuards {

    static final int MIN_FEATURES = 3;
    static final int MAX_FEATURES = 7;
    static final int TITLE_MAX = 150;

    private final PipelineSettings pipeline;
    private final ListingSettings settings;
    private final DecisionRepository decisions;
    private final CatalogAdminApi catalog;

    ListingGuards(
            PipelineSettings pipeline,
            ListingSettings settings,
            DecisionRepository decisions,
            CatalogAdminApi catalog) {
        this.pipeline = pipeline;
        this.settings = settings;
        this.decisions = decisions;
        this.catalog = catalog;
    }

    /** 类目信息（名称路径、合规申报项）；不是启用的叶子时为空。 */
    record CategoryCheck(CategoryIndex.Info info, Set<String> complianceFlags) {}

    Optional<CategoryCheck> category(Long categoryId) {
        if (categoryId == null) {
            return Optional.empty();
        }
        return new CategoryIndex(catalog.getCategoryTree()).leaf(categoryId).map(i -> {
            Set<String> flags = new LinkedHashSet<>(i.flags());
            flags.retainAll(ListingFlow.COMPLIANCE_FLAGS);
            return new CategoryCheck(i, flags);
        });
    }

    /** 毛利重算（候选必须已有测算）。 */
    LandedCost.Breakdown margin(CandidateRow c, Money price) {
        if (c.sourceCost() == null || c.shippingCost() == null) {
            throw new BizException(SelectionError.SEL_CANDIDATE_NOT_LISTABLE);
        }
        if (price == null || !price.isPositive()) {
            throw new BizException(SelectionError.SEL_MARGIN_BELOW_FLOOR);
        }
        return LandedCost.at(
                Money.usd(c.sourceCost()),
                Money.usd(c.shippingCost()),
                Money.usd(price.amount()),
                pipeline.costParams());
    }

    /** 上架内容（改内容重进时也查）。 */
    void content(ListingContent c, Set<String> allowedImages) {
        if (c == null
                || blank(c.title())
                || ListingDraftWriter.oneLine(c.title()).length() > TITLE_MAX
                || c.features().stream().filter(f -> !blank(f)).count() < MIN_FEATURES
                || c.features().size() > MAX_FEATURES
                || c.features().stream().anyMatch(ListingGuards::blank)
                || blank(c.description())
                || c.imageUrls().isEmpty()
                || !allowedImages.containsAll(c.imageUrls())) {
            throw new BizException(SelectionError.SEL_LISTING_CONTENT_INVALID);
        }
        CategoryCheck cat =
                category(c.categoryId()).orElseThrow(() -> new BizException(SelectionError.SEL_CATEGORY_NOT_ALLOWED));
        HardFilters.Limits limits = pipeline.limits();
        boolean blocked = cat.info().ancestors().stream().anyMatch(limits.blockedCategoryIds()::contains);
        boolean restricted = cat.info().restrictedType() != null
                && !cat.info().restrictedType().isBlank();
        boolean certification = cat.info().flags().stream().anyMatch(HardFilters.CERTIFICATION_FLAGS::contains);
        if (blocked || restricted || certification) {
            throw new BizException(SelectionError.SEL_CATEGORY_NOT_ALLOWED);
        }
        if (!cat.complianceFlags().isEmpty() && !c.complianceConfirmed()) {
            throw new BizException(SelectionError.SEL_LISTING_CONTENT_INVALID);
        }
    }

    /** LIST 决定的全部护栏。 */
    void list(
            CandidateRow c,
            ListingContent content,
            Set<String> allowedImages,
            Money price,
            Integer stockCap,
            LocalDate today) {
        if (!"PASSED".equals(c.status())) {
            throw new BizException(SelectionError.SEL_CANDIDATE_NOT_LISTABLE);
        }
        if (stockCap == null || stockCap < 1 || stockCap > settings.maxStockCap()) {
            throw new BizException(SelectionError.SEL_STOCK_CAP_INVALID);
        }
        content(content, allowedImages);
        LandedCost.Breakdown b = margin(c, price);
        if (b.marginRate().compareTo(pipeline.costParams().marginFloor()) < 0) {
            throw new BizException(SelectionError.SEL_MARGIN_BELOW_FLOOR);
        }
        if (decisions.listDecisionsOn(today) >= settings.perDay()) {
            throw new BizException(SelectionError.SEL_LISTING_DAILY_LIMIT);
        }
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
