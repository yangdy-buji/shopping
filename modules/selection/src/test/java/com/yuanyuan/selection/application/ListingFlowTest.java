package com.yuanyuan.selection.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.agent.api.AssetApi.AssetView;
import com.yuanyuan.agent.api.AssetApi.RegisterAssetCommand;
import com.yuanyuan.agent.api.AssetApi.Unusable;
import com.yuanyuan.agent.api.AssetApi.UsableResult;
import com.yuanyuan.agent.api.ContentGuardApi.ContentCheckResult;
import com.yuanyuan.agent.api.ContentGuardApi.Violation;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.ErrorCategory;
import com.yuanyuan.common.ErrorCode;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.FlagContext;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.product.api.BatchResult;
import com.yuanyuan.product.api.ChangeRequestStatus;
import com.yuanyuan.product.api.ListingProtocolApi.ClientType;
import com.yuanyuan.product.api.ListingProtocolApi.FieldDoc;
import com.yuanyuan.product.api.ListingProtocolApi.ListingCaller;
import com.yuanyuan.product.api.ListingProtocolApi.ListingSpec;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionOfferView;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionStatus;
import com.yuanyuan.product.api.ListingProtocolApi.SubmissionView;
import com.yuanyuan.product.api.PriceSellerApi.ChangePriceCommand;
import com.yuanyuan.product.api.PriceSellerApi.OfferPricesView;
import com.yuanyuan.product.api.PriceSellerApi.PriceChangeResult;
import com.yuanyuan.product.api.PriceSellerApi.PriceItemResult;
import com.yuanyuan.product.api.PriceSellerApi.PriceLineView;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.selection.api.SelectionDecisionApi;
import com.yuanyuan.selection.api.SelectionDecisionApi.ListingContent;
import com.yuanyuan.selection.infrastructure.DecisionRepository;
import com.yuanyuan.supply.api.BindingApi.BindCommand;
import com.yuanyuan.supply.api.BindingApi.BindingView;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SourceCatalogApi.SourceProductView;
import com.yuanyuan.supply.api.SourceCatalogApi.SourceVariantView;
import com.yuanyuan.supply.api.SupplierAdminApi.SupplierView;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.json.JsonMapper;

/**
 * 一键上架流程（平台 SPI 计划 X3 验收 {@code ListingFlowTest}）：各步替身在内存里模拟供应链、素材库、发品协议、价格与上下架，按外部接口的幂等语义实现
 * （登记按外部 id、发品按 externalRef + revision、绑定按 offer + 变体、改价按 requestId）。
 *
 * <ul>
 *   <li>正常流程停在发品审核等待，审核通过后走完，七步各只生效一次；
 *   <li>重进只执行没完成的步骤（已成功的步骤调用计数不变）；
 *   <li>任一步「调用前失败」或「调用成功但断点没写上就失败」后重进，最终只有一个提交、一条绑定、一次设价与上架；
 *   <li>文案命中红线 → 该步失败并给出原因；改文案后重进用新 revision 提交成功；
 *   <li>发品审核驳回 → ABORTED；价格待审批 → 等待；缺货 → 等待库存同步；可重试错误安排自动重试，业务错误不自动重试；
 *   <li>租约：别处正在执行时人工重进报 SEL_LISTING_BUSY。
 * </ul>
 */
class ListingFlowTest {

    static final long DECISION = 9001;
    static final long SUPPLIER = 77;
    static final Instant NOW = Instant.parse("2026-11-19T18:00:00Z");

    final JsonMapper json = JsonMapper.builder().build();
    final MemRepo repo = new MemRepo();
    final FakeGateways gw = new FakeGateways();
    final Map<String, String> config = new HashMap<>();
    final ListingSettings settings = new ListingSettings(flags(), sysConfig());
    final ListingFlow flow = new ListingFlow(repo, gw, settings, Clock.fixed(NOW, ZoneOffset.UTC));

    FeatureFlags flags() {
        return new FeatureFlags() {
            @Override
            public boolean isOn(String key, FlagContext context) {
                return true;
            }
        };
    }

    SysConfig sysConfig() {
        return key -> Optional.ofNullable(config.get(key));
    }

    ListingContent content(String title) {
        return new ListingContent(
                title,
                List.of("Fits most necks", "Three speeds", "USB-C charging"),
                "A light neck fan.\n\nCharges over USB-C.",
                List.of("https://img.example.com/fan-1.jpg", "https://img.example.com/fan-2.jpg"),
                1203L,
                "Generic",
                Map.of("color", "White"),
                true);
    }

    void newListing(ListingContent c) {
        repo.insertListing(
                1L,
                DECISION,
                5L,
                SUPPLIER,
                "FAN-1",
                "FAN-1-W",
                json.writeValueAsString(c),
                new BigDecimal("24.99"),
                40,
                "SOURCE_APPROVE",
                11L,
                LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
        repo.insertSteps(DECISION, SelectionDecisionApi.STEPS, LocalDateTime.ofInstant(NOW, ZoneOffset.UTC));
    }

    String status() {
        return repo.listing(DECISION).orElseThrow().status();
    }

    String stepStatus(String step) {
        return repo.steps(DECISION).stream()
                .filter(s -> s.step().equals(step))
                .findFirst()
                .orElseThrow()
                .status();
    }

    @Test
    void runsToReviewThenFinishesAfterApproval() {
        newListing(content("Bladeless Neck Fan, 3 Speeds"));
        flow.resume(DECISION, true);
        assertThat(status()).isEqualTo("WAITING");
        assertThat(stepStatus("REVIEW")).isEqualTo("WAITING");
        assertThat(repo.listing(DECISION).orElseThrow().submissionNo()).isEqualTo(gw.submissionNo(1));
        gw.approveAll();
        flow.resume(DECISION, false);
        assertThat(status()).isEqualTo("LISTED");
        assertThat(repo.listing(DECISION).orElseThrow().currentStep()).isEqualTo("DONE");
        assertThat(gw.calls)
                .containsEntry("importSource", 1)
                .containsEntry("approveSource", 1)
                .containsEntry("submit", 1)
                .containsEntry("bind", 1)
                .containsEntry("changePrice", 1)
                .containsEntry("onShelf", 1)
                .containsEntry("markSourceListed", 1);
        assertThat(gw.bindings).hasSize(1);
        assertThat(gw.submissions).hasSize(1);
        assertThat(gw.activePrice).isEqualByComparingTo("24.99");
        assertThat(gw.lastCaller.clientType()).isEqualTo(ClientType.SELECTION);
        assertThat(gw.lastCaller.operatorId()).isEqualTo(11L);
        assertThat(gw.lastMarkdown)
                .contains("externalRef: SEL-" + DECISION)
                .contains("revision: 1")
                .contains("publish: false")
                .contains("source: SUPPLIER_LICENSED")
                .contains("batteries: { type: NONE }")
                .contains("## Key Features\n- Fits most necks");
    }

    @Test
    void resumeOnlyRunsUnfinishedSteps() {
        newListing(content("Bladeless Neck Fan"));
        flow.resume(DECISION, true);
        Map<String, Integer> before = new LinkedHashMap<>(gw.calls);
        flow.resume(DECISION, false); // 仍在等审核：只轮询提交状态
        assertThat(gw.calls.get("importSource")).isEqualTo(before.get("importSource"));
        assertThat(gw.calls.get("submit")).isEqualTo(before.get("submit"));
        assertThat(gw.calls.get("registerAsset")).isEqualTo(before.get("registerAsset"));
        assertThat(gw.calls.get("submission")).isEqualTo(before.get("submission") + 1);
    }

    static List<Arguments> failurePoints() {
        List<Arguments> out = new ArrayList<>();
        for (String m :
                List.of("importSource", "registerAsset", "submit", "submission", "bind", "changePrice", "onShelf")) {
            out.add(Arguments.of(m, true));
            out.add(Arguments.of(m, false));
        }
        return out;
    }

    /** 每一步各注入一次失败（调用前抛 / 调用成功后抛），重进后最终只有一个提交、一条绑定。 */
    @ParameterizedTest(name = "{0} before={1}")
    @MethodSource("failurePoints")
    void failAtEachStepThenResume(String method, boolean before) {
        gw.failOnce(method, before);
        gw.approveAll(); // 审核即时通过，流程一次跑到注入失败的那一步
        newListing(content("Bladeless Neck Fan"));
        flow.resume(DECISION, true);
        assertThat(status()).isEqualTo("FAILED");
        assertThat(repo.listing(DECISION).orElseThrow().lastError()).contains("UNAVAILABLE_TEST");
        // 可重试错误安排了自动重试
        assertThat(repo.listing(DECISION).orElseThrow().nextRetryAt()).isNotNull();
        flow.resume(DECISION, true);
        assertThat(status()).isEqualTo("LISTED");
        assertThat(gw.submissions).as("发品提交").hasSize(1);
        assertThat(gw.bindings).as("绑定").hasSize(1);
        assertThat(gw.priceRequests).as("改价单").hasSize(1);
        assertThat(gw.onShelf).as("上架").containsExactly(gw.offerId);
        assertThat(gw.activePrice).isEqualByComparingTo("24.99");
    }

    @Test
    void redLineFailsSubmitThenEditedCopyResubmitsWithNewRevision() {
        gw.redLine = "Made in USA";
        newListing(content("Neck Fan Made in USA"));
        flow.resume(DECISION, true);
        assertThat(status()).isEqualTo("FAILED");
        assertThat(stepStatus("LISTING_SUBMIT")).isEqualTo("FAILED");
        assertThat(repo.listing(DECISION).orElseThrow().lastError())
                .contains("SEL_LISTING_CONTENT_BLOCKED")
                .contains("ORIGIN_CLAIM");
        assertThat(repo.listing(DECISION).orElseThrow().nextRetryAt())
                .as("业务错误不自动重试")
                .isNull();
        assertThat(gw.submissions).isEmpty();

        repo.updateContent(DECISION, json.writeValueAsString(content("Bladeless Neck Fan")), LocalDateTime.now());
        flow.resume(DECISION, true);
        assertThat(stepStatus("LISTING_SUBMIT")).isEqualTo("SUCCEEDED");
        assertThat(gw.submissions).hasSize(1);
    }

    @Test
    void validationFailureThenEditUsesNextRevision() {
        gw.validationFailsForRevision = 1;
        newListing(content("Neck Fan"));
        flow.resume(DECISION, true);
        assertThat(repo.listing(DECISION).orElseThrow().lastError()).contains("SEL_LISTING_VALIDATION_FAILED");
        // 不改内容重进：同一 revision（发品协议返回首次结果），仍失败
        flow.resume(DECISION, true);
        assertThat(gw.submissions).hasSize(1);
        repo.updateContent(DECISION, json.writeValueAsString(content("Neck Fan, 3 Speeds")), LocalDateTime.now());
        flow.resume(DECISION, true);
        assertThat(gw.submissions).hasSize(2);
        assertThat(gw.submissions.get(1).revision()).isEqualTo(2);
        assertThat(status()).isEqualTo("WAITING");
    }

    @Test
    void reviewRejectedAbortsFlow() {
        newListing(content("Neck Fan"));
        flow.resume(DECISION, true);
        gw.rejectAll();
        flow.resume(DECISION, false);
        assertThat(status()).isEqualTo("ABORTED");
        assertThat(repo.listing(DECISION).orElseThrow().lastError()).contains("SEL_LISTING_REVIEW_REJECTED");
        assertThat(gw.bindings).isEmpty();
    }

    @Test
    void priceApprovalAndStockWaitThenContinue() {
        gw.priceStatus = ChangeRequestStatus.PENDING_APPROVAL;
        gw.outOfStock = true;
        newListing(content("Neck Fan"));
        flow.resume(DECISION, true);
        gw.approveAll();
        flow.resume(DECISION, false);
        assertThat(stepStatus("PRICE")).isEqualTo("WAITING");
        assertThat(flowStep("PRICE").outputJson()).contains("PRICE_APPROVAL");
        gw.activePrice = new BigDecimal("24.99"); // 主管审批通过
        flow.resume(DECISION, false);
        assertThat(stepStatus("ON_SHELF")).isEqualTo("WAITING");
        assertThat(flowStep("ON_SHELF").outputJson()).contains("STOCK");
        gw.outOfStock = false; // 虚拟仓库存已同步
        flow.resume(DECISION, false);
        assertThat(status()).isEqualTo("LISTED");
        assertThat(gw.priceRequests).hasSize(1);
    }

    @Test
    void assetLibraryOffUsesSupplierImagesWithNote() {
        gw.assetReason = "LIBRARY_DISABLED";
        newListing(content("Neck Fan"));
        flow.resume(DECISION, true);
        assertThat(stepStatus("ASSET_REGISTER")).isEqualTo("SUCCEEDED");
        assertThat(flowStep("ASSET_REGISTER").outputJson()).contains("LIBRARY_DISABLED");
    }

    @Test
    void concurrentAssetRegisterIsRetriedInPlace() {
        gw.lockOnce = true;
        newListing(content("Neck Fan"));
        flow.resume(DECISION, true);
        assertThat(stepStatus("ASSET_REGISTER")).isEqualTo("SUCCEEDED");
        assertThat(status()).isEqualTo("WAITING");
    }

    @Test
    void unlicensedAssetFailsAsBusiness() {
        gw.assetReason = "NOT_LICENSED";
        newListing(content("Neck Fan"));
        flow.resume(DECISION, true);
        assertThat(repo.listing(DECISION).orElseThrow().lastError()).contains("SEL_LISTING_ASSET_UNUSABLE");
        assertThat(repo.listing(DECISION).orElseThrow().nextRetryAt()).isNull();
    }

    @Test
    void busyLeaseRejectsManualResume() {
        newListing(content("Neck Fan"));
        repo.leaseHeld = true;
        assertThatThrownBy(() -> flow.resume(DECISION, true))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "SEL_LISTING_BUSY");
        assertThat(gw.calls).isEmpty();
    }

    @Test
    void classifyRetryableVersusBusiness() {
        assertThat(ListingFlow.classify(new BizException(code(ErrorCategory.UNAVAILABLE))).kind)
                .isEqualTo("RETRYABLE");
        assertThat(ListingFlow.classify(new BizException(code(ErrorCategory.CONFLICT))).kind)
                .isEqualTo("RETRYABLE");
        assertThat(ListingFlow.classify(new BizException(code(ErrorCategory.BUSINESS_RULE))).kind)
                .isEqualTo("BUSINESS");
        assertThat(ListingFlow.classify(new BizException(code(ErrorCategory.INVALID_ARGUMENT))).kind)
                .isEqualTo("BUSINESS");
    }

    DecisionRepository.StepRow flowStep(String step) {
        return repo.steps(DECISION).stream()
                .filter(s -> s.step().equals(step))
                .findFirst()
                .orElseThrow();
    }

    static ErrorCode code(ErrorCategory c) {
        return new ErrorCode() {
            @Override
            public String code() {
                return "TEST_" + c.name();
            }

            @Override
            public ErrorCategory category() {
                return c;
            }

            @Override
            public String defaultMessage() {
                return "test";
            }
        };
    }

    // ---------------------------------------------------------------- 内存仓库

    static final class MemRepo extends DecisionRepository {
        ListingRow row;
        final Map<String, StepRow> steps = new LinkedHashMap<>();
        boolean leaseHeld;

        MemRepo() {
            super(null);
        }

        @Override
        public void insertListing(
                long id,
                long decisionId,
                long candidateId,
                long supplierId,
                String extProductId,
                String extVariantId,
                String contentJson,
                BigDecimal price,
                int stockCap,
                String firstStep,
                long createdBy,
                LocalDateTime now) {
            row = new ListingRow(
                    id,
                    decisionId,
                    candidateId,
                    supplierId,
                    extProductId,
                    extVariantId,
                    contentJson,
                    price,
                    stockCap,
                    "RUNNING",
                    firstStep,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    createdBy,
                    0,
                    now,
                    now);
        }

        @Override
        public Optional<ListingRow> listing(long decisionId) {
            return Optional.ofNullable(row).filter(r -> r.decisionId() == decisionId);
        }

        @Override
        public boolean claim(long decisionId, int version, LocalDateTime leaseUntil, LocalDateTime now) {
            if (leaseHeld || row.version() != version) {
                return false;
            }
            row = with(
                    row,
                    row.status(),
                    row.currentStep(),
                    row.lastError(),
                    row.nextRetryAt(),
                    row.listedAt(),
                    row.version() + 1);
            return true;
        }

        @Override
        public void release(
                long decisionId,
                String status,
                String currentStep,
                String lastError,
                LocalDateTime nextRetryAt,
                LocalDateTime listedAt,
                LocalDateTime now) {
            row = with(
                    row,
                    status,
                    currentStep,
                    lastError,
                    nextRetryAt,
                    listedAt == null ? row.listedAt() : listedAt,
                    row.version() + 1);
        }

        @Override
        public void recordRefs(
                long decisionId,
                Long sourceProductId,
                Long sourceVariantId,
                String submissionNo,
                Long productId,
                Long offerId,
                Long bindingId,
                LocalDateTime now) {
            ListingRow r = row;
            row = new ListingRow(
                    r.id(),
                    r.decisionId(),
                    r.candidateId(),
                    r.supplierId(),
                    r.extProductId(),
                    r.extVariantId(),
                    r.contentJson(),
                    r.price(),
                    r.stockCap(),
                    r.status(),
                    r.currentStep(),
                    sourceProductId != null ? sourceProductId : r.sourceProductId(),
                    sourceVariantId != null ? sourceVariantId : r.sourceVariantId(),
                    submissionNo != null ? submissionNo : r.submissionNo(),
                    productId != null ? productId : r.productId(),
                    offerId != null ? offerId : r.offerId(),
                    bindingId != null ? bindingId : r.bindingId(),
                    r.lastError(),
                    r.nextRetryAt(),
                    r.leaseUntil(),
                    r.listedAt(),
                    r.createdBy(),
                    r.version(),
                    r.createdAt(),
                    now);
        }

        @Override
        public void updateContent(long decisionId, String contentJson, LocalDateTime now) {
            ListingRow r = row;
            row = new ListingRow(
                    r.id(),
                    r.decisionId(),
                    r.candidateId(),
                    r.supplierId(),
                    r.extProductId(),
                    r.extVariantId(),
                    contentJson,
                    r.price(),
                    r.stockCap(),
                    r.status(),
                    r.currentStep(),
                    r.sourceProductId(),
                    r.sourceVariantId(),
                    r.submissionNo(),
                    r.productId(),
                    r.offerId(),
                    r.bindingId(),
                    r.lastError(),
                    r.nextRetryAt(),
                    r.leaseUntil(),
                    r.listedAt(),
                    r.createdBy(),
                    r.version(),
                    r.createdAt(),
                    now);
        }

        private static ListingRow with(
                ListingRow r,
                String status,
                String step,
                String error,
                LocalDateTime next,
                LocalDateTime listedAt,
                int version) {
            return new ListingRow(
                    r.id(),
                    r.decisionId(),
                    r.candidateId(),
                    r.supplierId(),
                    r.extProductId(),
                    r.extVariantId(),
                    r.contentJson(),
                    r.price(),
                    r.stockCap(),
                    status,
                    step,
                    r.sourceProductId(),
                    r.sourceVariantId(),
                    r.submissionNo(),
                    r.productId(),
                    r.offerId(),
                    r.bindingId(),
                    error,
                    next,
                    r.leaseUntil(),
                    listedAt,
                    r.createdBy(),
                    version,
                    r.createdAt(),
                    r.updatedAt());
        }

        @Override
        public void insertSteps(long decisionId, List<String> names, LocalDateTime now) {
            for (int i = 0; i < names.size(); i++) {
                steps.put(
                        names.get(i),
                        new StepRow(decisionId, names.get(i), i + 1, "PENDING", 0, null, null, null, now));
            }
        }

        @Override
        public List<StepRow> steps(long decisionId) {
            return List.copyOf(steps.values());
        }

        @Override
        public void saveStep(
                long decisionId,
                String step,
                String status,
                boolean attempted,
                String errorKind,
                String lastError,
                String outputJson,
                LocalDateTime now) {
            StepRow s = steps.get(step);
            steps.put(
                    step,
                    new StepRow(
                            decisionId,
                            step,
                            s.seq(),
                            status,
                            s.attempt() + (attempted ? 1 : 0),
                            errorKind,
                            lastError,
                            outputJson != null ? outputJson : s.outputJson(),
                            now));
        }
    }

    // ---------------------------------------------------------------- 外部替身

    /** 按外部接口幂等语义实现的内存替身；failOnce 在指定方法调用前或调用成功后抛一次可重试错误。 */
    static final class FakeGateways implements ListingGateways {
        final Map<String, Integer> calls = new LinkedHashMap<>();
        final Map<String, Boolean> failures = new HashMap<>();
        final List<SubmissionView> submissions = new ArrayList<>();
        final List<BindingView> bindings = new ArrayList<>();
        final List<String> priceRequests = new ArrayList<>();
        final List<Long> onShelf = new ArrayList<>();
        final long offerId = 3_000_001L;
        final long productId = 4_000_001L;
        String curation = SourceCatalogApi.CANDIDATE;
        String redLine;
        int validationFailsForRevision = -1;
        String assetReason;
        ChangeRequestStatus priceStatus = ChangeRequestStatus.APPLIED;
        boolean outOfStock;
        boolean lockOnce;
        BigDecimal activePrice;
        ListingCaller lastCaller;
        String lastMarkdown;
        SubmissionStatus reviewResult;

        void failOnce(String method, boolean before) {
            failures.put(method, before);
        }

        void approveAll() {
            reviewResult = SubmissionStatus.APPROVED;
        }

        void rejectAll() {
            reviewResult = SubmissionStatus.REJECTED;
        }

        String submissionNo(int revision) {
            return "LS-" + revision;
        }

        private void call(String m) {
            calls.merge(m, 1, Integer::sum);
            Boolean before = failures.get(m);
            if (Boolean.TRUE.equals(before)) {
                failures.remove(m);
                throw new BizException(unavailable());
            }
        }

        private <T> T after(String m, T result) {
            if (Boolean.FALSE.equals(failures.get(m))) {
                failures.remove(m);
                throw new BizException(unavailable());
            }
            return result;
        }

        private static ErrorCode unavailable() {
            return new ErrorCode() {
                @Override
                public String code() {
                    return "UNAVAILABLE_TEST";
                }

                @Override
                public ErrorCategory category() {
                    return ErrorCategory.UNAVAILABLE;
                }

                @Override
                public String defaultMessage() {
                    return "injected";
                }
            };
        }

        SourceProductView product() {
            return new SourceProductView(
                    600L,
                    SUPPLIER,
                    "FAN-1",
                    "Neck Fan",
                    "C1",
                    "ACTIVE",
                    curation,
                    null,
                    null,
                    List.of(new SourceVariantView(
                            601L,
                            "FAN-1-W",
                            "FAN1W",
                            Map.of("color", "White"),
                            260,
                            "200x150x80",
                            null,
                            Money.usd("6.00"),
                            "ACTIVE")));
        }

        @Override
        public SourceProductView importSource(long supplierId, String extProductId, long operatorId) {
            call("importSource");
            return after("importSource", product());
        }

        @Override
        public SourceProductView sourceProduct(long sourceProductId) {
            return product();
        }

        @Override
        public void approveSource(long sourceProductId, long operatorId) {
            call("approveSource");
            curation = SourceCatalogApi.APPROVED;
        }

        @Override
        public void markSourceListed(long sourceProductId, long operatorId) {
            call("markSourceListed");
            curation = SourceCatalogApi.LISTED;
        }

        @Override
        public SupplierView supplier(long supplierId) {
            return new SupplierView(
                    supplierId, "S", "Supplier", "memory", Set.of(), "OFFLINE", "US", 700L, 3, null, "ACTIVE", 0, NOW);
        }

        @Override
        public AssetView registerAsset(RegisterAssetCommand cmd) {
            call("registerAsset");
            if (lockOnce) {
                lockOnce = false;
                throw new IllegalStateException("lock wait timeout");
            }
            return after(
                    "registerAsset",
                    new AssetView(
                            Math.abs(cmd.sourceUrl().hashCode()),
                            "IMAGE",
                            cmd.sourceUrl(),
                            null,
                            null,
                            null,
                            null,
                            cmd.source(),
                            cmd.sourceRef(),
                            Set.of(),
                            null,
                            null,
                            null,
                            "ACTIVE",
                            0,
                            0,
                            NOW,
                            NOW,
                            null,
                            null));
        }

        @Override
        public UsableResult bindAssets(String refId, List<Long> assetIds) {
            if (assetReason != null) {
                return new UsableResult(
                        false,
                        List.of(),
                        assetIds.stream()
                                .map(id -> new Unusable(id, assetReason, "k"))
                                .toList());
            }
            return new UsableResult(true, assetIds, List.of());
        }

        @Override
        public ContentCheckResult checkContent(String text) {
            if (redLine != null && text.contains(redLine)) {
                int i = text.indexOf(redLine);
                return new ContentCheckResult(
                        false,
                        List.of(new Violation(
                                "ORIGIN_CLAIM", "R1", redLine, i, i + redLine.length(), "AGT_CONTENT.ORIGIN_CLAIM")),
                        true,
                        0);
            }
            return new ContentCheckResult(true, List.of(), true, 0);
        }

        @Override
        public ListingSpec spec(long categoryId) {
            return new ListingSpec(
                    false,
                    "listing-md/v1",
                    "c1203-0001",
                    categoryId,
                    "Home > Fans",
                    "",
                    "{}",
                    List.of(
                            new FieldDoc("attributes.color", "enum", true, null, List.of("White", "Black"), ""),
                            new FieldDoc("compliance.batteries", "object", true, null, List.of(), "")),
                    "",
                    "");
        }

        @Override
        public List<SubmissionView> submissions(ListingCaller caller, String externalRef) {
            return submissions.stream().map(this::current).toList();
        }

        private SubmissionView current(SubmissionView s) {
            if (s.status() == SubmissionStatus.IN_REVIEW && reviewResult != null) {
                return view(s.revision(), reviewResult, reviewResult == SubmissionStatus.APPROVED ? productId : null);
            }
            return s;
        }

        private SubmissionView view(int revision, SubmissionStatus status, Long product) {
            return new SubmissionView(
                    submissionNo(revision),
                    "SEL-" + DECISION,
                    revision,
                    1203L,
                    status,
                    false,
                    ClientType.SELECTION,
                    List.of(),
                    status == SubmissionStatus.VALIDATION_FAILED ? 1 : 0,
                    0,
                    List.of(new SubmissionOfferView("SEL-" + DECISION, offerId, product, "NEW_PRODUCT", "DRAFT")),
                    NOW,
                    null);
        }

        @Override
        public SubmissionView submit(ListingCaller caller, String markdown) {
            call("submit");
            lastCaller = caller;
            lastMarkdown = markdown;
            int revision = Integer.parseInt(markdown.replaceAll("(?s).*\\nrevision: (\\d+)\\n.*", "$1"));
            SubmissionView existing = submissions.stream()
                    .filter(s -> s.revision() == revision)
                    .findFirst()
                    .orElse(null);
            if (existing == null) {
                existing = view(
                        revision,
                        revision == validationFailsForRevision
                                ? SubmissionStatus.VALIDATION_FAILED
                                : SubmissionStatus.IN_REVIEW,
                        null);
                submissions.add(existing);
            }
            return after("submit", current(existing));
        }

        @Override
        public SubmissionView submission(ListingCaller caller, String submissionNo) {
            call("submission");
            SubmissionView s = submissions.stream()
                    .filter(x -> x.submissionNo().equals(submissionNo))
                    .findFirst()
                    .orElseThrow();
            return after("submission", current(s));
        }

        @Override
        public BindingView bind(BindCommand cmd) {
            call("bind");
            BindingView b = new BindingView(
                    8_000_001L,
                    cmd.offerId(),
                    cmd.productId(),
                    cmd.supplierId(),
                    cmd.sourceVariantId(),
                    "FAN-1-W",
                    1,
                    10,
                    cmd.warehouseId(),
                    cmd.stockCap(),
                    true,
                    0);
            if (bindings.stream()
                    .noneMatch(x -> x.offerId() == cmd.offerId() && x.sourceVariantId() == cmd.sourceVariantId())) {
                bindings.add(b);
            }
            return after("bind", b);
        }

        @Override
        public List<BindingView> bindings(long offerId) {
            return bindings.stream().filter(b -> b.offerId() == offerId).toList();
        }

        @Override
        public PriceChangeResult changePrice(ChangePriceCommand cmd) {
            call("changePrice");
            if (!priceRequests.contains(cmd.requestId())) {
                priceRequests.add(cmd.requestId());
                if (priceStatus == ChangeRequestStatus.APPLIED) {
                    activePrice = cmd.items().getFirst().amount().amount();
                }
            }
            return after(
                    "changePrice",
                    new PriceChangeResult(
                            cmd.requestId(),
                            List.of(new PriceItemResult(offerId, PriceType.REGULAR, priceStatus, List.of(), "", 1L))));
        }

        @Override
        public PriceChangeResult confirmPrice(String requestId, long operatorId) {
            return new PriceChangeResult(
                    requestId,
                    List.of(new PriceItemResult(
                            offerId, PriceType.REGULAR, ChangeRequestStatus.APPLIED, List.of(), "", 1L)));
        }

        @Override
        public OfferPricesView offerPrices(long offerId) {
            List<PriceLineView> lines = activePrice == null
                    ? List.of()
                    : List.of(new PriceLineView(
                            1L,
                            PriceType.REGULAR,
                            Money.usd(activePrice),
                            NOW,
                            null,
                            "ACTIVE",
                            null,
                            null,
                            1L,
                            null,
                            NOW));
            return new OfferPricesView(offerId, productId, 1L, lines, null);
        }

        @Override
        public BatchResult onShelf(long offer) {
            call("onShelf");
            if (outOfStock) {
                return new BatchResult(List.of(), Map.of(offer, "OUT_OF_STOCK"));
            }
            if (!onShelf.contains(offer)) {
                onShelf.add(offer);
            }
            return after("onShelf", new BatchResult(List.of(offer), Map.of()));
        }
    }
}
