package com.yuanyuan.supply.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.ClaimLine;
import com.yuanyuan.spi.supply.ClaimOptions;
import com.yuanyuan.spi.supply.ClaimPort;
import com.yuanyuan.spi.supply.ClaimRef;
import com.yuanyuan.spi.supply.ClaimRequest;
import com.yuanyuan.spi.supply.ClaimType;
import com.yuanyuan.spi.supply.SupplierCapability;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.supply.api.SupplyClaimApi;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.domain.ClaimProgress;
import com.yuanyuan.supply.infrastructure.ClaimRepository;
import com.yuanyuan.supply.infrastructure.ClaimRepository.ClaimRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.LineRow;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.PoRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 索赔提交与人工处理（平台 SPI S9 步骤 1，供应链页「6. 售后索赔」第 3–4 步；platform-spi #905、#906）。S6 的草稿（claim_no = 售后单号，
 * 行 = 订单行 itemId 与平台件数）在这里提交：先按所选行的采购实付算可赔上限（AI 自动化页护栏「金额不超过采购成本」），超出不调用供应商；
 * 再取 claimOptions（可选类型、原因码、CJ 的 maxRefund）；事务外 createClaim（claimNo 幂等，结果未知时同号再调一次），新事务写回。
 * 证据只收运营给的 https 链接：售后的买家图片在售后模块，供应链依赖售后会成环（S6-3 同因），见 platform-spi #906。
 */
@Service
class ClaimService implements SupplyClaimApi {

    private static final Logger log = LoggerFactory.getLogger(ClaimService.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ClaimRepository claims;
    private final PurchaseOrderRepository pos;
    private final SupplierRepository suppliers;
    private final SupplierCalls calls;
    private final ClaimTracker tracker;
    private final SupplyExceptions exceptions;
    private final SupplySettings settings;
    private final TransactionTemplate tx;
    private final Clock clock;

    ClaimService(
            ClaimRepository claims,
            PurchaseOrderRepository pos,
            SupplierRepository suppliers,
            SupplierCalls calls,
            ClaimTracker tracker,
            SupplyExceptions exceptions,
            SupplySettings settings,
            TransactionTemplate tx,
            Clock clock) {
        this.claims = claims;
        this.pos = pos;
        this.suppliers = suppliers;
        this.calls = calls;
        this.tracker = tracker;
        this.exceptions = exceptions;
        this.settings = settings;
        this.tx = tx;
        this.clock = clock;
    }

    @Override
    public List<ClaimView> list(String status, int limit) {
        int n = Math.max(1, Math.min(limit, 500));
        return claims.list(status == null || status.isBlank() ? null : status.trim(), n).stream()
                .map(this::view)
                .toList();
    }

    @Override
    public ClaimView get(String claimNo) {
        return view(load(claimNo));
    }

    /**
     * 把草稿索赔提交给供应商：索赔开关 supply.claims 关闭抛 SUP_CLAIM_DISABLED；已提交（有 extClaimId 且非线下）的重复调用返回当前视图，
     * 其他非 DRAFT 抛 SUP_CLAIM_STATUS。
     * 类型只收 REFUND / RESHIP，退款须带正金额；金额超过所选行可索赔上限或供应商给的 maxRefund 抛 SUP_CLAIM_AMOUNT_EXCEEDS，
     * 供应商不支持索赔抛 SUP_CLAIM_UNSUPPORTED。
     * 先查 claimOptions 再 createClaim；返回 SUP_CLAIM_UNAVAILABLE 时以 claimNo 为幂等键同号再调一次。
     * 成功后在事务里条件更新为已提交（影响 0 行抛 SUP_CONCURRENT_UPDATE），关闭 CLAIM_PENDING、CLAIM_DEADLINE 异常；
     * 供应商返回状态不是 SUBMITTED 的按返回结果推进。
     */
    @Override
    public ClaimView submit(String claimNo, ClaimSubmitCommand cmd) {
        requireEnabled();
        ClaimRow c = load(claimNo);
        if (!ClaimProgress.DRAFT.equals(c.status())) {
            if (c.extClaimId() != null && !c.offline()) {
                return view(c); // 已提交：重复调用返回当前视图
            }
            throw new BizException(SupplyError.SUP_CLAIM_STATUS);
        }
        PoRow po = po(c);
        Map<Long, Integer> wanted = lines(c);
        Money max = maxAmount(po, wanted);
        String type = resolveType(c, cmd);
        Money amount = cmd.amount();
        checkAmount(type, amount, max);
        if (!supportsClaims(po)) {
            throw new BizException(SupplyError.SUP_CLAIM_UNSUPPORTED);
        }
        List<URI> evidence = evidence(cmd.evidenceUrls());
        if (po.extOrderId() == null) {
            throw new BizException(SupplyError.SUP_CLAIM_STATUS);
        }
        SupplierOrderRef ref = SupplierOrderRef.of(po.extOrderId(), po.poNo());
        List<ClaimLine> claimLines = claimLines(po, wanted);
        ClaimOptions options = claimCall(po, (port, ctx) -> port.claimOptions(ctx, ref, claimLines));
        ClaimType claimType = ClaimType.valueOf(type);
        checkOptions(options, claimType, amount);
        String reason = resolveReason(c, cmd, options);
        ClaimRequest req =
                new ClaimRequest(c.claimNo(), ref, claimType, claimLines, reason, cmd.description(), evidence);
        com.yuanyuan.spi.supply.ClaimView v = createClaim(po, req);
        String evidenceJson =
                JSON.writeValueAsString(evidence.stream().map(URI::toString).toList());
        markSubmitted(c, claimNo, cmd, type, reason, amount, evidenceJson, v);
        log.info(
                "supplier claim submitted: claim={} po={} ext={} type={}",
                claimNo,
                po.poNo(),
                v.ref().claimId(),
                type);
        return get(claimNo);
    }

    /** 解析索赔类型：命令没给时沿用草稿的类型；只收 REFUND / RESHIP，否则抛 SUP_INVALID_ARGUMENT。 */
    private static String resolveType(ClaimRow c, ClaimSubmitCommand cmd) {
        String type = cmd.type() == null || cmd.type().isBlank()
                ? c.type()
                : cmd.type().trim().toUpperCase(Locale.ROOT);
        if (!"REFUND".equals(type) && !"RESHIP".equals(type)) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        return type;
    }

    /** 金额校验：退款须带正金额（SUP_INVALID_ARGUMENT），超过所选行可索赔上限抛 SUP_CLAIM_AMOUNT_EXCEEDS。 */
    private static void checkAmount(String type, Money amount, Money max) {
        if ("REFUND".equals(type) && (amount == null || !amount.isPositive())) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        if (amount != null && amount.greaterThan(max)) {
            throw new BizException(SupplyError.SUP_CLAIM_AMOUNT_EXCEEDS);
        }
    }

    /** 按供应商给的索赔选项校验：类型不在可选范围抛 SUP_CLAIM_STATUS，金额超过 maxRefund 抛 SUP_CLAIM_AMOUNT_EXCEEDS。 */
    private static void checkOptions(ClaimOptions options, ClaimType claimType, Money amount) {
        if (!options.types().isEmpty() && !options.types().contains(claimType)) {
            throw new BizException(SupplyError.SUP_CLAIM_STATUS);
        }
        String maxRefund = options.attributes().get("maxRefund");
        if (amount != null && maxRefund != null && amount.amount().compareTo(new BigDecimal(maxRefund)) > 0) {
            throw new BizException(SupplyError.SUP_CLAIM_AMOUNT_EXCEEDS);
        }
    }

    /** 索赔原因：命令给了用命令的，否则取供应商选项的第一个原因码，选项没有时沿用草稿的原因码。 */
    private static String resolveReason(ClaimRow c, ClaimSubmitCommand cmd, ClaimOptions options) {
        return cmd.reasonCode() != null && !cmd.reasonCode().isBlank()
                ? cmd.reasonCode().trim()
                : options.reasonCodes().isEmpty()
                        ? c.reasonCode()
                        : options.reasonCodes().getFirst();
    }

    /** 向供应商建索赔；返回 SUP_CLAIM_UNAVAILABLE 时以 claimNo 为幂等键同号再调一次。 */
    private com.yuanyuan.spi.supply.ClaimView createClaim(PoRow po, ClaimRequest req) {
        com.yuanyuan.spi.supply.ClaimView created;
        try {
            created = claimCall(po, (port, ctx) -> port.createClaim(ctx, req));
        } catch (BizException e) {
            if (!SupplyError.SUP_CLAIM_UNAVAILABLE.equals(e.errorCode())) {
                throw e;
            }
            // 结果未知或暂时不可用：claimNo 是幂等键，同号再调一次（供应商按业务单号去重，不会重复建单）
            created = claimCall(po, (port, ctx) -> port.createClaim(ctx, req));
        }
        return created;
    }

    /**
     * 在事务里条件更新为已提交（影响 0 行抛 SUP_CONCURRENT_UPDATE），关闭 CLAIM_PENDING、CLAIM_DEADLINE 异常；
     * 供应商返回状态不是 SUBMITTED 的按返回结果推进。
     */
    private void markSubmitted(
            ClaimRow c,
            String claimNo,
            ClaimSubmitCommand cmd,
            String type,
            String reason,
            Money amount,
            String evidenceJson,
            com.yuanyuan.spi.supply.ClaimView v) {
        tx.executeWithoutResult(s -> {
            if (claims.markSubmitted(
                            c.id(),
                            c.version(),
                            type,
                            reason,
                            v.ref().claimId(),
                            v.rawStatus(),
                            amount == null ? null : amount.amount(),
                            evidenceJson,
                            truncate(cmd.description(), 500),
                            clock.instant())
                    == 0) {
                throw new BizException(SupplyError.SUP_CONCURRENT_UPDATE);
            }
            exceptions.closeOpen(
                    AftersaleClaimListener.CLAIM_PENDING, SupplyExceptions.REF_CLAIM, claimNo, "SUBMITTED");
            exceptions.closeOpen(SupplyExceptions.CLAIM_DEADLINE, SupplyExceptions.REF_CLAIM, claimNo, "SUBMITTED");
            if (v.status() != com.yuanyuan.spi.supply.ClaimStatus.SUBMITTED) {
                tracker.apply(claimNo, v);
            }
        });
    }

    @Override
    public ClaimView cancel(String claimNo, long operatorId) {
        requireEnabled();
        ClaimRow c = load(claimNo);
        if (ClaimProgress.DRAFT.equals(c.status())) {
            tx.executeWithoutResult(s -> {
                if (claims.move(c.id(), c.version(), ClaimProgress.CANCELLED, null, null, null, clock.instant()) == 0) {
                    throw new BizException(SupplyError.SUP_CONCURRENT_UPDATE);
                }
                exceptions.closeOpen(
                        AftersaleClaimListener.CLAIM_PENDING, SupplyExceptions.REF_CLAIM, claimNo, "CANCELLED");
                exceptions.closeOpen(SupplyExceptions.CLAIM_DEADLINE, SupplyExceptions.REF_CLAIM, claimNo, "CANCELLED");
            });
            return get(claimNo);
        }
        if (!ClaimProgress.SUBMITTED.equals(c.status()) && !ClaimProgress.PROCESSING.equals(c.status())) {
            throw new BizException(SupplyError.SUP_CLAIM_STATUS);
        }
        PoRow po = po(c);
        claimCall(po, (port, ctx) -> {
            port.cancelClaim(ctx, new ClaimRef(c.extClaimId(), c.claimNo()));
            return Boolean.TRUE;
        });
        tx.executeWithoutResult(s -> {
            if (claims.move(c.id(), c.version(), ClaimProgress.CANCELLED, "CANCELLED", null, null, clock.instant())
                    == 0) {
                throw new BizException(SupplyError.SUP_CONCURRENT_UPDATE);
            }
        });
        return get(claimNo);
    }

    @Override
    public ClaimView reply(String claimNo, String message, List<String> evidenceUrls, long operatorId) {
        requireEnabled();
        ClaimRow c = load(claimNo);
        if (c.extClaimId() == null
                || c.offline()
                || !ClaimProgress.open(c.status()) && !ClaimProgress.REJECTED.equals(c.status())) {
            throw new BizException(SupplyError.SUP_CLAIM_STATUS);
        }
        if (message == null || message.isBlank() || message.length() > 2000) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        List<URI> evidence = evidence(evidenceUrls);
        PoRow po = po(c);
        claimCall(po, (port, ctx) -> {
            port.reply(ctx, new ClaimRef(c.extClaimId(), c.claimNo()), message.strip(), evidence);
            return Boolean.TRUE;
        });
        return get(claimNo);
    }

    @Override
    public ClaimView recordOffline(String claimNo, OfflineResultCommand cmd) {
        requireEnabled();
        ClaimRow c = load(claimNo);
        if (!ClaimProgress.DRAFT.equals(c.status()) && !ClaimProgress.SUBMITTED.equals(c.status())) {
            throw new BizException(SupplyError.SUP_CLAIM_STATUS);
        }
        PoRow po = po(c);
        if (c.extClaimId() != null || supportsClaims(po)) {
            throw new BizException(SupplyError.SUP_CLAIM_STATUS); // 有索赔端口的走在线提交与跟踪
        }
        if (cmd.note() == null || cmd.note().isBlank() || cmd.note().length() > 500) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        BigDecimal settled = null;
        if (cmd.approved()) {
            Money amount = cmd.amount() == null ? Money.zero(Currency.getInstance(c.currency())) : cmd.amount();
            if (amount.isNegative()) {
                throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
            }
            if (amount.greaterThan(maxAmount(po, lines(c)))) {
                throw new BizException(SupplyError.SUP_CLAIM_AMOUNT_EXCEEDS);
            }
            settled = amount.amount();
        }
        BigDecimal s0 = settled;
        String status = cmd.approved() ? ClaimProgress.APPROVED : ClaimProgress.REJECTED;
        tx.executeWithoutResult(s -> {
            if (claims.recordOffline(c.id(), c.version(), status, s0, cmd.note().strip(), clock.instant()) == 0) {
                throw new BizException(SupplyError.SUP_CONCURRENT_UPDATE);
            }
            exceptions.closeOpen(SupplyExceptions.CLAIM_DEADLINE, SupplyExceptions.REF_CLAIM, claimNo, status);
            claims.find(claimNo).ifPresent(tracker::settleIfDone);
        });
        log.info("offline supplier claim recorded: claim={} status={} amount={}", claimNo, status, s0);
        return get(claimNo);
    }

    // ---------------------------------------------------------------- 内部

    private void requireEnabled() {
        if (!settings.claimsEnabled()) {
            throw new BizException(SupplyError.SUP_CLAIM_DISABLED);
        }
    }

    private ClaimRow load(String claimNo) {
        if (claimNo == null || claimNo.isBlank()) {
            throw new BizException(SupplyError.SUP_CLAIM_NOT_FOUND);
        }
        return claims.find(claimNo.trim()).orElseThrow(() -> new BizException(SupplyError.SUP_CLAIM_NOT_FOUND));
    }

    private PoRow po(ClaimRow c) {
        return pos.findPo(c.poId()).orElseThrow(() -> new BizException(SupplyError.SUP_CLAIM_NOT_FOUND));
    }

    /** 草稿的行：订单行 itemId → 平台件数（S6 写进 line_items 的 lineNo 是 itemId）。 */
    static Map<Long, Integer> lines(ClaimRow c) {
        Map<Long, Integer> out = new LinkedHashMap<>();
        if (c.lineItemsJson() == null) {
            return out;
        }
        for (JsonNode n : JSON.readTree(c.lineItemsJson())) {
            out.merge(
                    Long.parseLong(n.get("lineNo").asString()),
                    n.get("quantity").asInt(),
                    Integer::sum);
        }
        return out;
    }

    /**
     * 可赔上限 = 所选行的采购实付：行实付（货源单价 × 货源件数）× 索赔件数 ÷ 平台件数。草稿没有行时为整张采购单实付。
     */
    Money maxAmount(PoRow po, Map<Long, Integer> wanted) {
        Currency cur = Currency.getInstance(po.currency());
        if (wanted.isEmpty()) {
            return Money.of(po.actualTotal() == null ? BigDecimal.ZERO : po.actualTotal(), cur);
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (LineRow l : pos.lines(po.id())) {
            Integer q = wanted.get(l.itemId());
            if (q == null || l.orderQty() <= 0) {
                continue;
            }
            BigDecimal unit = l.actualUnitCost() != null ? l.actualUnitCost() : l.expectedUnitCost();
            BigDecimal lineTotal = unit.multiply(BigDecimal.valueOf(l.qty()));
            sum = sum.add(lineTotal
                    .multiply(BigDecimal.valueOf(Math.min(q, l.orderQty())))
                    .divide(BigDecimal.valueOf(l.orderQty()), 2, RoundingMode.HALF_UP));
        }
        return Money.of(sum, cur);
    }

    /** 平台行 → 供应商索赔行（采购单行号、货源变体、货源件数）。 */
    List<ClaimLine> claimLines(PoRow po, Map<Long, Integer> wanted) {
        List<ClaimLine> out = new ArrayList<>();
        for (LineRow l : pos.lines(po.id())) {
            Integer q = wanted.isEmpty() ? Integer.valueOf(l.orderQty()) : wanted.get(l.itemId());
            if (q == null || q <= 0 || l.orderQty() <= 0) {
                continue;
            }
            int source = Math.max(1, (int) Math.round((double) Math.min(q, l.orderQty()) * l.qty() / l.orderQty()));
            out.add(new ClaimLine(l.lineNo(), l.extVariantId(), source));
        }
        if (out.isEmpty()) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        return out;
    }

    private boolean supportsClaims(PoRow po) {
        try {
            return calls.call(
                    po.providerCode(),
                    po.connectionId(),
                    po.bizCode(),
                    (p, ctx) -> p.claims().isPresent());
        } catch (SpiException e) {
            throw new BizException(SupplyError.SUP_CLAIM_UNAVAILABLE);
        }
    }

    private boolean declaresClaims(String providerCode, String connectionId) {
        return calls.declares(providerCode, connectionId, SupplierCapability.CLAIM_REFUND)
                || calls.declares(providerCode, connectionId, SupplierCapability.CLAIM_RESHIP);
    }

    private <R> R claimCall(PoRow po, BiFunction<ClaimPort, com.yuanyuan.spi.CallContext, R> f) {
        try {
            return calls.call(
                    po.providerCode(),
                    po.connectionId(),
                    po.bizCode(),
                    (p, ctx) -> f.apply(p.claims().orElseThrow(() -> SpiException.unsupported("claims")), ctx));
        } catch (SpiException e) {
            log.warn("supplier claim call failed: po={} kind={} reason={}", po.poNo(), e.kind(), e.reasonCode());
            throw switch (e.kind()) {
                case UNSUPPORTED -> new BizException(SupplyError.SUP_CLAIM_UNSUPPORTED);
                case INVALID_REQUEST, BUSINESS_REJECTED -> new BizException(SupplyError.SUP_INVALID_ARGUMENT);
                default -> new BizException(SupplyError.SUP_CLAIM_UNAVAILABLE);
            };
        }
    }

    private static List<URI> evidence(List<String> urls) {
        List<URI> out = new ArrayList<>();
        if (urls == null) {
            return out;
        }
        if (urls.size() > 10) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        for (String u : urls) {
            if (u == null || u.isBlank()) {
                continue;
            }
            URI uri;
            try {
                uri = URI.create(u.trim());
            } catch (IllegalArgumentException e) {
                throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
            }
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null) {
                throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
            }
            out.add(uri);
        }
        return out;
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private ClaimView view(ClaimRow c) {
        PoRow po = pos.findPo(c.poId()).orElse(null);
        Currency cur = Currency.getInstance(c.currency() == null ? SiteContext.currencyCode() : c.currency());
        Map<Long, Integer> wanted = lines(c);
        Map<Long, String> lineNos = new LinkedHashMap<>();
        if (po != null) {
            pos.lines(po.id()).forEach(l -> lineNos.put(l.itemId(), l.lineNo()));
        }
        List<ClaimLineView> lineViews = wanted.entrySet().stream()
                .map(e -> new ClaimLineView(e.getKey(), lineNos.getOrDefault(e.getKey(), ""), e.getValue()))
                .toList();
        return new ClaimView(
                c.claimNo(),
                c.aftersaleNo(),
                c.supplierId(),
                tracker.supplierName(c.supplierId()),
                po == null ? "" : po.providerCode(),
                po == null ? "" : po.poNo(),
                po == null ? "" : po.orderNo(),
                c.type(),
                c.reasonCode(),
                c.status(),
                c.extClaimId(),
                c.extStatus(),
                c.requestedAmount() == null ? null : Money.of(c.requestedAmount(), cur),
                c.settledAmount() == null ? null : Money.of(c.settledAmount(), cur),
                po == null ? null : maxAmount(po, wanted),
                c.settlementType(),
                c.offline(),
                po != null && declaresClaims(po.providerCode(), po.connectionId()),
                lineViews,
                c.deadlineAt(),
                c.submittedAt(),
                c.settledAt(),
                c.createdAt(),
                c.version());
    }
}
