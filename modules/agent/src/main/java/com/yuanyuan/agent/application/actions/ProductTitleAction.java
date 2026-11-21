package com.yuanyuan.agent.application.actions;

import com.yuanyuan.agent.api.AgentAction;
import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.DryRunResult;
import com.yuanyuan.agent.api.LimitKind;
import com.yuanyuan.agent.api.LimitSpec;
import com.yuanyuan.agent.api.RiskProfile;
import com.yuanyuan.agent.api.RollbackHandle;
import com.yuanyuan.agent.api.ValidationResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.CatalogAdminApi.ProductAdminView;
import com.yuanyuan.product.api.CatalogAdminApi.SaveProductCommand;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.spi.BizContext;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 示例动作 {@code product.title.update}（平台 SPI 计划 N2 步骤 6）：改产品标题，经商品模块已有的后台保存接口 {@link CatalogAdminApi#saveProduct}
 * （先 {@code getProduct} 取当前内容，只换标题、带版本条件更新，媒体与详情不传即不改），效果等同运营在产品编辑页只改标题后保存。
 *
 * <ul>
 *   <li>输入：{@code productId}（或 {@code offerId}，按商品快照取产品）、{@code newTitle}、{@code reason}；
 *   <li>校验：标题非空、不超过 150 字（与发品协议同一上限）、与当前不同；产品存在且可编辑（未停用、未封禁）。禁用词与内容红线检查在 G1；
 *   <li>限额键：{@code perDay}（每个业务日自动执行次数）、{@code perProductPerWeek}（同一产品每个业务周自动执行次数，AI 自动化页「每个商品每周最多一次」）；
 *   <li>风险四问：可撤回、不涉及金额、买家看得到（高）、无法律风险 → 起始级别不超过 L1；
 *   <li>回滚：句柄记旧标题与新标题；撤销时当前标题已不是本动作写入的（被人或别的动作改过）即拒绝（AGT_ROLLBACK_CONFLICT），不覆盖别人的修改。
 * </ul>
 */
@Component
class ProductTitleAction implements AgentAction<ProductTitleAction.Input, ProductTitleAction.Output> {

    static final String CODE = "product.title.update";
    static final int TITLE_MAX = 150;

    /** @param reason 改动理由（展示用，可空） */
    record Input(Long productId, Long offerId, String newTitle, String reason) {}

    record Output(long productId, String oldTitle, String newTitle, int version) {}

    private final CatalogAdminApi catalog;
    private final OfferInternalApi offers;

    ProductTitleAction(CatalogAdminApi catalog, OfferInternalApi offers) {
        this.catalog = catalog;
        this.offers = offers;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String name() {
        return "改商品标题";
    }

    @Override
    public Class<Input> inputType() {
        return Input.class;
    }

    @Override
    public LimitSpec limits() {
        Map<String, LimitKind> keys = new LinkedHashMap<>();
        keys.put("perDay", LimitKind.COUNT_PER_DAY);
        keys.put("perProductPerWeek", LimitKind.COUNT_PER_TARGET_PER_WEEK);
        return new LimitSpec(keys);
    }

    @Override
    public RiskProfile risk() {
        return new RiskProfile(false, false, true, false);
    }

    @Override
    public ValidationResult validate(Input input, BizContext biz) {
        String title = input.newTitle() == null ? "" : input.newTitle().strip();
        if (title.isEmpty()) {
            return ValidationResult.fail("title.blank");
        }
        if (title.length() > TITLE_MAX) {
            return ValidationResult.fail("title.tooLong");
        }
        Optional<ProductAdminView> product = product(input);
        if (product.isEmpty()) {
            return ValidationResult.fail("product.notFound");
        }
        ProductStatus status = product.get().status();
        if (status == ProductStatus.RETIRED || status == ProductStatus.BLOCKED) {
            return ValidationResult.fail("product.notEditable");
        }
        if (title.equals(product.get().title())) {
            return ValidationResult.fail("title.unchanged");
        }
        return ValidationResult.ok();
    }

    @Override
    public DryRunResult dryRun(Input input) {
        ProductAdminView p = product(input).orElseThrow(() -> new BizException(AgentError.AGT_ACTION_INVALID_INPUT));
        String title = input.newTitle().strip();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("productId", p.productId());
        details.put("oldTitle", p.title());
        details.put("newTitle", title);
        return new DryRunResult(
                "product:" + p.productId(), "\"" + p.title() + "\" → \"" + title + "\"", details, null, null);
    }

    @Override
    public Output execute(Input input, String idempotencyKey, long operatorId) {
        ProductAdminView p = product(input).orElseThrow(() -> new BizException(AgentError.AGT_ACTION_INVALID_INPUT));
        String title = input.newTitle().strip();
        int version = save(p, title, idempotencyKey, operatorId);
        return new Output(p.productId(), p.title(), title, version);
    }

    @Override
    public Optional<RollbackHandle> rollbackHandle(Output out) {
        Map<String, String> data = new LinkedHashMap<>();
        data.put("productId", String.valueOf(out.productId()));
        data.put("oldTitle", out.oldTitle());
        data.put("newTitle", out.newTitle());
        return Optional.of(new RollbackHandle(data));
    }

    @Override
    public void rollback(RollbackHandle handle, String idempotencyKey, long operatorId) {
        ProductAdminView p = catalog.getProduct(Long.parseLong(handle.get("productId")));
        if (!handle.get("newTitle").equals(p.title())) {
            throw new BizException(AgentError.AGT_ROLLBACK_CONFLICT);
        }
        save(p, handle.get("oldTitle"), idempotencyKey, operatorId);
    }

    private Optional<ProductAdminView> product(Input input) {
        Long productId = input.productId();
        if (productId == null && input.offerId() != null) {
            productId = offers.batchGetOfferSnapshot(List.of(input.offerId())).stream()
                    .findFirst()
                    .map(OfferInternalApi.OfferSnapshotView::productId)
                    .orElse(null);
        }
        if (productId == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(catalog.getProduct(productId));
        } catch (BizException e) {
            return Optional.empty();
        }
    }

    /** 只换标题：媒体与详情传 null（不改），其余取当前值，版本条件更新，来源保持产品原来源。 */
    private int save(ProductAdminView p, String title, String requestId, long operatorId) {
        return catalog.saveProduct(new SaveProductCommand(
                        requestId,
                        p.productId(),
                        p.version(),
                        p.familyId(),
                        p.type(),
                        p.gtin(),
                        p.brandId(),
                        p.modelNumber(),
                        title,
                        p.variantAttrs(),
                        p.attrs(),
                        p.mainImage(),
                        null,
                        null,
                        p.taxCode(),
                        p.weightLb(),
                        p.serviceSpec(),
                        p.compliance(),
                        p.shipRestriction(),
                        p.dataSource(),
                        p.bulletPoints(),
                        p.inTheBox(),
                        p.netContent(),
                        operatorId))
                .version();
    }
}
