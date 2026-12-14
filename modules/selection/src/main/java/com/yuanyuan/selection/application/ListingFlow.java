package com.yuanyuan.selection.application;

import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.RegisterAssetCommand;
import com.yuanyuan.agent.api.AssetApi.UsableResult;
import com.yuanyuan.agent.api.ContentGuardApi.ContentCheckResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.ChangeRequestStatus;
import com.yuanyuan.product.api.ChangeSource;
import com.yuanyuan.product.api.ListingProtocolApi;
import com.yuanyuan.product.api.ListingProtocolApi.ClientType;
import com.yuanyuan.product.api.ListingProtocolApi.FieldDoc;
import com.yuanyuan.product.api.ListingProtocolApi.Issue;
import com.yuanyuan.product.api.ListingProtocolApi.IssueSeverity;
import com.yuanyuan.product.api.ListingProtocolApi.ListingCaller;
import com.yuanyuan.product.api.ListingProtocolApi.ListingSpec;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionOfferView;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionStatus;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionView;
import com.yuanyuan.product.api.PriceSellerApi.ChangePriceCommand;
import com.yuanyuan.product.api.PriceSellerApi.PriceChangeResult;
import com.yuanyuan.product.api.PriceSellerApi.PriceItem;
import com.yuanyuan.product.api.PriceSellerApi.PriceItemResult;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.selection.api.SelectionDecisionApi.ListingContent;
import com.yuanyuan.selection.api.SelectionError;
import com.yuanyuan.selection.domain.DedupKeys;
import com.yuanyuan.selection.infrastructure.DecisionRepository;
import com.yuanyuan.selection.infrastructure.DecisionRepository.ListingRow;
import com.yuanyuan.selection.infrastructure.DecisionRepository.StepRow;
import com.yuanyuan.supply.api.BindingApi.BindCommand;
import com.yuanyuan.supply.api.BindingApi.BindingView;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SourceCatalogApi.SourceProductView;
import com.yuanyuan.supply.api.SourceCatalogApi.SourceVariantView;
import com.yuanyuan.supply.api.SupplierAdminApi.SupplierView;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 一键上架的可续传流程（平台 SPI 计划 X3；评审页 A3；选品页「人工确认与一键上架」）：七步依次调用其他模块的 api，每步结果写
 * {@code sel_listing_flow}（决策 × 步骤一行），失败停在该步；重进从第一个没成功的步骤继续，永不回退已完成的步骤。
 *
 * <ol>
 *   <li>SOURCE_APPROVE：{@code SourceCatalogApi.importFromCatalog} 登记货源（按外部 id 幂等），候选 → 通过（已通过 / 已发品视为成功）；
 *   <li>ASSET_REGISTER：货源图片登记进素材库（按地址幂等）并按站内用途登记引用；素材库开关关闭时按货源缺省授权直接用原图（记提示）；
 *   <li>LISTING_SUBMIT：文案过内容红线 → listing-md/v1 提交（调用方类型 SELECTION，externalRef = SEL-决策 id；revision 在调用前落盘，
 *       重进用同一 revision，发品协议按（卖家, externalRef, revision）幂等；已有同 revision 的有效提交直接沿用）；
 *   <li>REVIEW：等待发品审核（人在现有审核页操作；「审核须另一人」开关同样适用）；驳回则流程结束（ABORTED），决定回到候选；
 *   <li>BIND：{@code BindingApi.bind}，仓 = 供应商虚拟仓，库存上限 = 预览里的上限（已有同 offer + 变体的绑定视为成功）；
 *   <li>PRICE：{@code PriceSellerApi.changePrices}（requestId = sel:决策 id:price，来源 AGENT），需二次确认的自动确认，待审批则等待；
 *   <li>ON_SHELF：{@code OfferSellerApi.onShelf}（已在架视为成功；缺货 = 等虚拟仓库存同步），货源 → 已发品。
 * </ol>
 *
 * 执行前认领租约（条件更新 version），同一实例同时只有一个执行者。外部调用不在事务里，每步结果单独落库。错误分类：可重试（依赖不可用、限流、
 * 超时、并发冲突与未预期异常）由 {@link ListingFlowRetryJob} 按 5 分钟 × 2^次数自动重试；业务拒绝等人在详情页重试。
 */
@Component
public class ListingFlow {

    private static final Logger log = LoggerFactory.getLogger(ListingFlow.class);

    static final String SUCCEEDED = "SUCCEEDED";
    static final String WAITING = "WAITING";
    static final String FAILED = "FAILED";
    static final String PENDING = "PENDING";
    static final String RETRYABLE = "RETRYABLE";
    static final String BUSINESS = "BUSINESS";
    static final Duration LEASE = Duration.ofMinutes(10);
    static final Duration POLL = Duration.ofMinutes(5);
    static final Set<String> COMPLIANCE_FLAGS = Set.of("PROP65", "HAZMAT", "BATTERIES");

    /** 一步的结果。 */
    sealed interface Outcome permits Done, Wait {}

    /** 成功（output 为该步产出）。 */
    record Done(ObjectNode output) implements Outcome {}

    /** 等待外部事件（发品审核、价格审批、库存同步）。 */
    record Wait(String waitingFor, ObjectNode output) implements Outcome {}

    /** 步骤失败（code 为 {@link SelectionError} 或下游错误码）。 */
    static final class StepFailure extends RuntimeException {
        final String kind;
        final String code;
        final boolean terminal;

        StepFailure(String kind, String code, String detail, boolean terminal) {
            super(detail, null, false, false);
            this.kind = kind;
            this.code = code;
            this.terminal = terminal;
        }

        static StepFailure business(SelectionError code, String detail) {
            return new StepFailure(BUSINESS, code.code(), detail, false);
        }

        String text() {
            return getMessage() == null || getMessage().isBlank() ? code : code + ": " + getMessage();
        }
    }

    private final DecisionRepository repo;
    private final ListingGateways gw;
    private final ListingSettings settings;
    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();

    ListingFlow(DecisionRepository repo, ListingGateways gw, ListingSettings settings, Clock clock) {
        this.repo = repo;
        this.gw = gw;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * 从断点继续执行，直到完成、等待或失败。
     *
     * @param manual 人工触发：流程正被别处执行时抛 {@code SEL_LISTING_BUSY}；自动触发时直接返回
     * @return 执行后的实例
     */
    public ListingRow resume(long decisionId, boolean manual) {
        ListingRow l =
                repo.listing(decisionId).orElseThrow(() -> new BizException(SelectionError.SEL_LISTING_NOT_FOUND));
        if ("LISTED".equals(l.status()) || "ABORTED".equals(l.status())) {
            return l;
        }
        LocalDateTime now = now();
        if (!repo.claim(decisionId, l.version(), now.plus(LEASE), now)) {
            if (manual) {
                throw new BizException(SelectionError.SEL_LISTING_BUSY);
            }
            return repo.listing(decisionId).orElseThrow();
        }
        boolean released = false;
        try {
            run(decisionId);
            released = true;
        } finally {
            if (!released) {
                // 未预期的异常（如数据库不可用）：释放租约，按可重试安排下一次
                LocalDateTime t = now();
                repo.release(decisionId, FAILED, current(decisionId), "INTERNAL", t.plus(POLL), null, t);
            }
        }
        return repo.listing(decisionId).orElseThrow();
    }

    private String current(long decisionId) {
        return repo.steps(decisionId).stream()
                .filter(s -> !SUCCEEDED.equals(s.status()))
                .map(StepRow::step)
                .findFirst()
                .orElse("DONE");
    }

    private void run(long decisionId) {
        for (StepRow s : repo.steps(decisionId)) {
            if (SUCCEEDED.equals(s.status())) {
                continue;
            }
            ListingRow l = repo.listing(decisionId).orElseThrow();
            Outcome outcome;
            try {
                outcome = execute(s, l);
            } catch (StepFailure f) {
                fail(l, s, f);
                return;
            } catch (BizException e) {
                fail(l, s, classify(e));
                return;
            } catch (RuntimeException e) {
                log.warn(
                        "listing flow step {} failed decision={} error={}",
                        s.step(),
                        decisionId,
                        e.getClass().getSimpleName());
                fail(l, s, new StepFailure(RETRYABLE, "INTERNAL", e.getClass().getSimpleName(), false));
                return;
            }
            LocalDateTime now = now();
            if (outcome instanceof Wait w) {
                w.output().put("waitingFor", w.waitingFor());
                repo.saveStep(decisionId, s.step(), WAITING, true, null, null, write(w.output()), now);
                repo.release(decisionId, WAITING, s.step(), null, now.plus(POLL), null, now);
                return;
            }
            Done d = (Done) outcome;
            repo.saveStep(decisionId, s.step(), SUCCEEDED, true, null, null, write(d.output()), now);
            recordRefs(decisionId, d.output(), now);
        }
        LocalDateTime now = now();
        repo.release(decisionId, "LISTED", "DONE", null, null, now, now);
    }

    private void fail(ListingRow l, StepRow s, StepFailure f) {
        LocalDateTime now = now();
        repo.saveStep(l.decisionId(), s.step(), FAILED, true, f.kind, f.text(), null, now);
        if (f.terminal) {
            repo.release(l.decisionId(), "ABORTED", s.step(), s.step() + " " + f.text(), null, null, now);
            return;
        }
        LocalDateTime next = null;
        int attempts = s.attempt() + 1;
        if (RETRYABLE.equals(f.kind) && attempts <= settings.maxAutoRetries()) {
            next = now.plus(POLL.multipliedBy(1L << Math.min(attempts, 10)));
        }
        repo.release(l.decisionId(), FAILED, s.step(), s.step() + " " + f.text(), next, null, now);
    }

    /** 下游错误：依赖不可用、限流、内部错误与并发冲突可重试，其余为业务拒绝。 */
    static StepFailure classify(BizException e) {
        ErrorCategory c = e.category();
        boolean retryable = c == ErrorCategory.UNAVAILABLE
                || c == ErrorCategory.RATE_LIMITED
                || c == ErrorCategory.INTERNAL
                || c == ErrorCategory.CONFLICT;
        return new StepFailure(retryable ? RETRYABLE : BUSINESS, e.code(), e.getMessage(), false);
    }

    private void recordRefs(long decisionId, JsonNode out, LocalDateTime now) {
        repo.recordRefs(
                decisionId,
                longOrNull(out, "sourceProductId"),
                longOrNull(out, "sourceVariantId"),
                out.hasNonNull("submissionNo") ? out.path("submissionNo").asString() : null,
                longOrNull(out, "productId"),
                longOrNull(out, "offerId"),
                longOrNull(out, "bindingId"),
                now);
    }

    private static Long longOrNull(JsonNode n, String f) {
        return n.hasNonNull(f) ? n.path(f).asLong() : null;
    }

    // ------------------------------------------------------------------ 七步

    Outcome execute(StepRow s, ListingRow l) {
        return switch (s.step()) {
            case "SOURCE_APPROVE" -> sourceApprove(l);
            case "ASSET_REGISTER" -> assetRegister(l);
            case "LISTING_SUBMIT" -> listingSubmit(s, l);
            case "REVIEW" -> review(l);
            case "BIND" -> bind(l);
            case "PRICE" -> price(l);
            case "ON_SHELF" -> onShelf(l);
            default -> throw new IllegalStateException("unknown step " + s.step());
        };
    }

    private Outcome sourceApprove(ListingRow l) {
        SourceProductView p = gw.importSource(l.supplierId(), l.extProductId(), l.createdBy());
        SourceVariantView v = p.variants().stream()
                .filter(x -> x.extVariantId().equals(l.extVariantId()))
                .findFirst()
                .orElseThrow(() -> StepFailure.business(
                        SelectionError.SEL_CANDIDATE_NOT_LISTABLE,
                        "source variant " + l.extVariantId() + " not found"));
        switch (p.curationStatus()) {
            case SourceCatalogApi.CANDIDATE -> gw.approveSource(p.sourceProductId(), l.createdBy());
            case SourceCatalogApi.APPROVED, SourceCatalogApi.LISTED -> {}
            default ->
                throw StepFailure.business(
                        SelectionError.SEL_CANDIDATE_NOT_LISTABLE, "source curation " + p.curationStatus());
        }
        ObjectNode out = json.createObjectNode();
        out.put("sourceProductId", p.sourceProductId());
        out.put("sourceVariantId", v.sourceVariantId());
        return new Done(out);
    }

    private Outcome assetRegister(ListingRow l) {
        ListingContent c = content(l);
        List<Long> ids = new ArrayList<>();
        for (String url : c.imageUrls()) {
            ids.add(registerOnce(new RegisterAssetCommand(
                            "IMAGE",
                            url,
                            null,
                            null,
                            null,
                            null,
                            AssetApi.SOURCE_SUPPLIER_PREFIX + l.supplierId(),
                            l.sourceProductId() == null ? null : String.valueOf(l.sourceProductId()),
                            null,
                            null,
                            null,
                            null,
                            l.createdBy()))
                    .assetId());
        }
        UsableResult r = gw.bindAssets(String.valueOf(l.decisionId()), ids);
        ObjectNode out = json.createObjectNode();
        ids.forEach(out.putArray("assetIds")::add);
        if (!r.allUsable()) {
            boolean libraryOff = r.unusable().stream().allMatch(u -> "LIBRARY_DISABLED".equals(u.reason()));
            if (!libraryOff) {
                throw StepFailure.business(
                        SelectionError.SEL_LISTING_ASSET_UNUSABLE,
                        r.unusable().stream()
                                .map(u -> u.assetId() + " " + u.reason())
                                .collect(Collectors.joining(", ")));
            }
            // 素材库未启用（agent.assets 关闭）：按货源缺省授权（只许站内）直接用原图，记提示
            out.put("note", "LIBRARY_DISABLED");
        }
        return new Done(out);
    }

    /**
     * 登记一张素材；供应链入库事件触发的素材登记（agent 的 SupplierAssetListener）可能与本步同时登记同一地址，
     * 唯一键上的锁等待或死锁按幂等登记原地重试一次，仍失败再按可重试错误交给自动重试。
     */
    private AssetApi.AssetView registerOnce(RegisterAssetCommand cmd) {
        try {
            return gw.registerAsset(cmd);
        } catch (BizException e) {
            throw e;
        } catch (RuntimeException e) {
            log.info("asset register retried once after {}", e.getClass().getSimpleName());
            return gw.registerAsset(cmd);
        }
    }

    /** 文案按内容红线检查的原文（标题、卖点、描述）。 */
    static String copyText(ListingContent c) {
        StringBuilder sb = new StringBuilder(ListingDraftWriter.oneLine(c.title())).append('\n');
        c.features().forEach(f -> sb.append(ListingDraftWriter.oneLine(f)).append('\n'));
        return sb.append(c.description() == null ? "" : c.description()).toString();
    }

    ListingCaller caller(ListingRow l) {
        return new ListingCaller(
                ListingGateways.SELLER_ID,
                ClientType.SELECTION,
                "selection",
                Set.of(ListingProtocolApi.SCOPE_WRITE),
                l.createdBy(),
                null);
    }

    /**
     * 上架流程的提交发品步骤：文案（标题、卖点、描述）先过内容红线，不通过为业务失败 SEL_LISTING_CONTENT_BLOCKED；没有类目为 SEL_CATEGORY_NOT_ALLOWED。
     * 内容哈希（内容 + 类目规格 etag）与本步上次输出相同时沿用原 revision，否则取已有提交的最大 revision + 1，并在调用前先写本步断点。
     * 同一 revision 已有被受理的提交就复用，否则按类目规格生成文档经发品协议提交；状态不是 SUBMITTED / IN_REVIEW / APPROVED / PUBLISHED 为
     * SEL_LISTING_VALIDATION_FAILED。
     * 输出 revision、内容哈希、提交号与首个 offerId。
     */
    private Outcome listingSubmit(StepRow s, ListingRow l) {
        ListingContent c = content(l);
        String text = copyText(c);
        ContentCheckResult check = gw.checkContent(text);
        if (!check.passed()) {
            throw StepFailure.business(
                    SelectionError.SEL_LISTING_CONTENT_BLOCKED,
                    check.violations().stream()
                            .map(v -> v.code() + " \"" + v.matched() + "\"")
                            .distinct()
                            .collect(Collectors.joining(", ")));
        }
        if (c.categoryId() == null) {
            throw StepFailure.business(SelectionError.SEL_CATEGORY_NOT_ALLOWED, "no category");
        }
        ListingSpec spec = gw.spec(c.categoryId());
        Map<String, String> attrTypes = new LinkedHashMap<>();
        for (FieldDoc f : spec.fields()) {
            if (f.path().startsWith("attributes.")) {
                attrTypes.put(f.path().substring("attributes.".length()), f.type());
            }
        }
        SourceVariantView variant = l.sourceProductId() == null
                ? null
                : gw.sourceProduct(l.sourceProductId()).variants().stream()
                        .filter(v -> v.extVariantId().equals(l.extVariantId()))
                        .findFirst()
                        .orElse(null);
        Set<String> flags = complianceFlags(spec);
        String hash = DedupKeys.sha256(l.contentJson() + "|" + spec.etag());
        ListingCaller caller = caller(l);
        String ref = ListingDraftWriter.externalRef(l.decisionId());
        List<SubmissionView> existing = gw.submissions(caller, ref);
        JsonNode prev = read(s.outputJson());
        int revision;
        if (hash.equals(prev.path("contentHash").asString(""))) {
            revision = prev.path("revision").asInt();
        } else {
            revision =
                    existing.stream().mapToInt(SubmissionView::revision).max().orElse(0) + 1;
            // 调用前落盘：发品成功而本步断点没写上时，重进用同一 revision（发品协议按 revision 幂等）
            ObjectNode pre = json.createObjectNode();
            pre.put("revision", revision);
            pre.put("contentHash", hash);
            repo.saveStep(l.decisionId(), s.step(), s.status(), false, s.errorKind(), s.lastError(), write(pre), now());
        }
        final int rev = revision;
        Optional<SubmissionView> active = existing.stream()
                .filter(x -> x.revision() == rev && accepted(x.status()))
                .findFirst();
        SubmissionView v = active.orElseGet(() -> gw.submit(
                caller,
                ListingDraftWriter.markdown(new ListingDraftWriter.DocInput(
                        l.decisionId(), rev, spec.etag(), c, variant, l.extProductId(), flags, attrTypes))));
        if (!accepted(v.status())) {
            throw StepFailure.business(SelectionError.SEL_LISTING_VALIDATION_FAILED, issues(v.issues(), v.status()));
        }
        ObjectNode out = json.createObjectNode();
        out.put("revision", rev);
        out.put("contentHash", hash);
        out.put("submissionNo", v.submissionNo());
        v.offers().stream().findFirst().ifPresent(o -> out.put("offerId", o.offerId()));
        return new Done(out);
    }

    /** 类目要求申报的合规项（规格里必填的 compliance.prop65 / hazmat / batteries）。 */
    static Set<String> complianceFlags(ListingSpec spec) {
        Set<String> out = new LinkedHashSet<>();
        for (FieldDoc f : spec.fields()) {
            if (!f.required()) {
                continue;
            }
            switch (f.path()) {
                case "compliance.prop65" -> out.add("PROP65");
                case "compliance.hazmat" -> out.add("HAZMAT");
                case "compliance.batteries" -> out.add("BATTERIES");
                default -> {}
            }
        }
        return out;
    }

    private static boolean accepted(SubmissionStatus s) {
        return s == SubmissionStatus.SUBMITTED
                || s == SubmissionStatus.IN_REVIEW
                || s == SubmissionStatus.APPROVED
                || s == SubmissionStatus.PUBLISHED;
    }

    private static String issues(List<Issue> issues, SubmissionStatus status) {
        String s = issues.stream()
                .filter(i -> i.severity() == IssueSeverity.ERROR)
                .limit(5)
                .map(i -> i.code()
                        + (i.location() != null && i.location().path() != null
                                ? " " + i.location().path()
                                : "")
                        + (i.location() != null && i.location().section() != null
                                ? " " + i.location().section()
                                : ""))
                .collect(Collectors.joining(", "));
        return s.isEmpty() ? String.valueOf(status) : s;
    }

    private Outcome review(ListingRow l) {
        SubmissionView v = gw.submission(caller(l), l.submissionNo());
        ObjectNode out = json.createObjectNode();
        switch (v.status()) {
            case SUBMITTED, IN_REVIEW -> {
                return new Wait("REVIEW", out);
            }
            case APPROVED, PUBLISHED -> {
                SubmissionOfferView o = v.offers().stream().findFirst().orElse(null);
                if (o == null || o.productId() == null) {
                    return new Wait("REVIEW", out);
                }
                out.put("productId", o.productId());
                out.put("offerId", o.offerId());
                return new Done(out);
            }
            case REJECTED ->
                throw new StepFailure(
                        BUSINESS,
                        SelectionError.SEL_LISTING_REVIEW_REJECTED.code(),
                        v.issues().stream()
                                .map(i -> i.code() + (i.message() == null ? "" : " " + i.message()))
                                .limit(3)
                                .collect(Collectors.joining("; ")),
                        true);
            default ->
                throw StepFailure.business(SelectionError.SEL_LISTING_VALIDATION_FAILED, String.valueOf(v.status()));
        }
    }

    private Outcome bind(ListingRow l) {
        ObjectNode out = json.createObjectNode();
        for (BindingView b : gw.bindings(l.offerId())) {
            if (b.supplierId() == l.supplierId() && b.sourceVariantId() == l.sourceVariantId() && b.active()) {
                out.put("bindingId", b.bindingId());
                return new Done(out);
            }
        }
        SupplierView sup = gw.supplier(l.supplierId());
        if (sup.warehouseId() == null) {
            throw StepFailure.business(SelectionError.SEL_LISTING_NO_WAREHOUSE, "supplier " + l.supplierId());
        }
        BindingView b = gw.bind(new BindCommand(
                l.offerId(),
                l.productId(),
                l.supplierId(),
                l.sourceVariantId(),
                1,
                10,
                sup.warehouseId(),
                BigDecimal.valueOf(l.stockCap()),
                l.createdBy()));
        out.put("bindingId", b.bindingId());
        out.put("warehouseId", sup.warehouseId());
        return new Done(out);
    }

    static String priceRequestId(long decisionId) {
        return "sel:" + decisionId + ":price";
    }

    private Outcome price(ListingRow l) {
        Money target = Money.of(l.price(), SiteContext.currency());
        String requestId = priceRequestId(l.decisionId());
        ObjectNode out = json.createObjectNode();
        out.put("requestId", requestId);
        if (priceActive(l.offerId(), target)) {
            return new Done(out);
        }
        PriceChangeResult r = gw.changePrice(new ChangePriceCommand(
                requestId,
                ChangeSource.AGENT,
                "selection listing " + l.decisionId(),
                List.of(new PriceItem(l.offerId(), PriceType.REGULAR, target, null, null)),
                l.createdBy()));
        PriceItemResult item = r.items().getFirst();
        if (item.status() == ChangeRequestStatus.NEED_CONFIRM) {
            item = gw.confirmPrice(requestId, l.createdBy()).items().stream()
                    .filter(i -> i.offerId() == l.offerId())
                    .findFirst()
                    .orElse(item);
        }
        out.put("changeRequestId", item.changeRequestId());
        out.put("priceStatus", item.status().name());
        return switch (item.status()) {
            case APPLIED -> new Done(out);
            case PENDING_APPROVAL, NEED_CONFIRM ->
                priceActive(l.offerId(), target) ? new Done(out) : new Wait("PRICE_APPROVAL", out);
            default -> {
                if (priceActive(l.offerId(), target)) {
                    yield new Done(out);
                }
                throw StepFailure.business(
                        SelectionError.SEL_LISTING_PRICE_REJECTED,
                        item.hits().stream().map(Object::toString).collect(Collectors.joining(", ")));
            }
        };
    }

    private boolean priceActive(long offerId, Money target) {
        return gw.offerPrices(offerId).lines().stream()
                .anyMatch(p -> p.type() == PriceType.REGULAR
                        && "ACTIVE".equals(p.status())
                        && p.amount() != null
                        && p.amount().amount().compareTo(target.amount()) == 0);
    }

    private Outcome onShelf(ListingRow l) {
        BatchResult r = gw.onShelf(l.offerId());
        ObjectNode out = json.createObjectNode();
        if (!r.succeeded().contains(l.offerId())) {
            String reasons = r.failed().getOrDefault(l.offerId(), "");
            if (reasons.contains("OUT_OF_STOCK")) {
                // 虚拟仓可售数由供应链库存同步写入（绑定之后的下一次同步），等它到
                return new Wait("STOCK", out);
            }
            throw StepFailure.business(SelectionError.SEL_LISTING_SHELF_BLOCKED, reasons);
        }
        if (l.sourceProductId() != null) {
            SourceProductView p = gw.sourceProduct(l.sourceProductId());
            if (SourceCatalogApi.APPROVED.equals(p.curationStatus())) {
                gw.markSourceListed(l.sourceProductId(), l.createdBy());
            }
        }
        return new Done(out);
    }

    // ------------------------------------------------------------------ 工具

    ListingContent content(ListingRow l) {
        return contentOf(json, l.contentJson());
    }

    static ListingContent contentOf(JsonMapper json, String s) {
        try {
            return json.readValue(s, ListingContent.class);
        } catch (RuntimeException e) {
            throw StepFailure.business(SelectionError.SEL_LISTING_CONTENT_INVALID, "content unreadable");
        }
    }

    private JsonNode read(String s) {
        if (s == null || s.isBlank()) {
            return json.createObjectNode();
        }
        try {
            return json.readTree(s);
        } catch (RuntimeException e) {
            return json.createObjectNode();
        }
    }

    private String write(JsonNode n) {
        return json.writeValueAsString(n);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
