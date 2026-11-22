package com.yuanyuan.selection.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.selection.api.SelectionQueryApi.CandidateDetailView;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 人工确认与一键上架（平台 SPI 计划 X3；选品页「人工确认与一键上架」、评审页 A3 / B12；设计变更 platform-spi #640–#659）。
 *
 * <p>「通过并上架」是可续传的流程，不是一个事务：选品只记决定与进度，七步依次调用供应链、素材库、发品协议、价格、上下架的 api
 * （入库 → 素材 → 发品协议 → 审核 → 绑定 → 设价 → 上架），每步幂等（键 = 决策 id + 步骤），任一步失败后重进从断点继续，最终只生成一个商品与一条绑定。
 * 动作网关（N2）合并前，人在后台确认即执行；网关合并后改为 {@code listing.publish}（L1）经收件箱批准后执行，校验用同一套护栏。
 *
 * <p>文案一律资源 key：驳回原因 {@code SELECTION_REJECT_REASON.*}，步骤失败的错误码见 {@link SelectionError}。
 */
public interface SelectionDecisionApi {

    String LIST = "LIST";
    String WATCH = "WATCH";
    String REJECT = "REJECT";

    /** 驳回原因：利润低、风险高、不符合定位、货源质量、其他（其他须写说明）。 */
    List<String> REJECT_REASONS = List.of("LOW_MARGIN", "HIGH_RISK", "OFF_POSITIONING", "SOURCE_QUALITY", "OTHER");

    /** 流程七步（顺序即执行顺序）。 */
    List<String> STEPS =
            List.of("SOURCE_APPROVE", "ASSET_REGISTER", "LISTING_SUBMIT", "REVIEW", "BIND", "PRICE", "ON_SHELF");

    /** 今天（洛杉矶业务日）。 */
    LocalDate today();

    /** 开关 selection.enabled 与 selection.listing 都打开（否则决策只能观察 / 驳回）。 */
    boolean listingEnabled();

    /** 候选的工作台：详情、信号证据、同主题货源对比、上架预览、最近一次决定与上架进度。 */
    Optional<CandidateWorkspace> workspace(long candidateId);

    /**
     * 生成（或重新生成）上架文案草稿：经供应链只读接口取货源图片与属性，AI 写标题、卖点、描述与类目属性（{@code selection-listing-draft/v1}）；
     * AI 不可用时以货源标题为草稿（卖点与描述由人补）。草稿保存后，预览以它为缺省值。总开关关闭时 {@code SEL_DISABLED}。
     */
    ListingPreview generateDraft(long candidateId, long operatorId);

    /** 改价试算：按该候选的货源价与运费、当前成本参数，用 {@code LandedCost.at} 重算到手成本与毛利（前端不复制公式）。 */
    PriceCheck priceCheck(long candidateId, Money price);

    /**
     * 做决定。WATCH：{@code selection.watch-days} 天内不再出现在今日推荐；REJECT：必选原因（OTHER 须写说明），同一主题 {@code selection.suppress-days}
     * 天内不再推荐；LIST：开关 {@code selection.listing} 打开时，按护栏校验（毛利不低于底线、类目开放、候选通过硬过滤、库存上限不超过
     * 动作策略 {@code maxStockCap}、当日已上架数小于策略 {@code perDay}、内容齐全）后经动作网关提交 {@code listing.publish}（AGW）：L1 进「待我处理」，
     * 批准后才记决定并启动流程（同步跑到第一个等待或失败的步骤）；网关关闭时 {@code AGT_GATEWAY_DISABLED}。同一候选已有进行中的决定时
     * {@code SEL_ALREADY_DECIDED}。
     */
    DecisionResult decide(DecideCommand cmd);

    /** 上架进度列表（最近的在前）。@param status 可空：RUNNING / WAITING / FAILED / LISTED / ABORTED */
    List<ListingView> listings(String status, int limit);

    Optional<ListingView> listing(long decisionId);

    /**
     * 人工重进：从断点继续（不回退已完成的步骤）。content 不为空时先改上架内容（只允许在发品提交被接受之前，否则 {@code SEL_LISTING_NOT_RETRYABLE}），
     * 改过内容的发品提交用新的 revision。流程正在别处执行时 {@code SEL_LISTING_BUSY}。
     */
    ListingView retry(RetryCommand cmd);

    /**
     * 上架内容（listing-md/v1 草稿的来源）。
     *
     * @param features 3–7 条卖点
     * @param imageUrls 第一张为主图；只能用货源图片（素材库按站内授权校验）
     * @param brand 品牌，没有为 Generic
     * @param attributes 类目属性（编码 → 值；多值以 ", " 分隔）
     * @param complianceConfirmed 类目要求合规申报（Prop 65、危险品、电池）时，运营确认「无需 Prop 65 警示、非危险品、不含电池」；
     *     草稿按此申报，商品实际带电或属危险品的不能一键上架（走供应链后台的发品草稿人工填写）
     */
    record ListingContent(
            String title,
            List<String> features,
            String description,
            List<String> imageUrls,
            Long categoryId,
            String brand,
            Map<String, String> attributes,
            boolean complianceConfirmed) {

        public ListingContent {
            features = features == null ? List.of() : List.copyOf(features);
            imageUrls = imageUrls == null ? List.of() : List.copyOf(imageUrls);
            attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
        }
    }

    /**
     * @param draftSource AI（AI 草稿）/ DEFAULT（没有草稿或 AI 不可用：货源标题）
     * @param draftOutcome 最近一次生成草稿的结果（OK、DISABLED、UNAVAILABLE…；没生成过为空）
     * @param sourceImages 可选的货源图片
     * @param deliveryMaxDays 运费试算的最慢天数（只展示）
     * @param complianceFlags 当前类目要求申报的合规项（PROP65 / HAZMAT / BATTERIES；非空时须勾选 complianceConfirmed）
     * @param categoryPath 当前类目的名称路径（类目不可用时为空）
     */
    record ListingPreview(
            ListingContent content,
            String draftSource,
            String draftOutcome,
            List<String> complianceFlags,
            String categoryPath,
            List<String> sourceImages,
            Money price,
            int stockCap,
            int maxStockCap,
            Integer deliveryMinDays,
            Integer deliveryMaxDays) {}

    record PriceCheck(
            Money price,
            Money sourceCost,
            Money shipping,
            Money paymentFee,
            Money returnReserve,
            Money cac,
            Money landedCost,
            Money marginAmount,
            BigDecimal marginRate,
            BigDecimal marginFloor,
            boolean meetsFloor) {}

    /** 信号证据（只放 https 链接）。 */
    record EvidenceView(
            String sourceCode,
            LocalDate bizDate,
            String subject,
            String metricType,
            BigDecimal strength,
            List<String> evidenceUrls) {}

    /** 同主题的其他货源（同一业务日的前 3 个）。 */
    record SiblingView(
            long candidateId,
            String title,
            String imageUrl,
            long supplierId,
            String extProductId,
            String status,
            Money sourceCost,
            Money shippingCost,
            Money suggestedPrice,
            BigDecimal marginRate,
            BigDecimal total,
            Integer rank) {}

    record DecisionView(
            long decisionId,
            long candidateId,
            String decision,
            String reasonCode,
            String note,
            String aiRecommendation,
            LocalDate watchUntil,
            long decidedBy,
            Instant decidedAt) {}

    /**
     * @param status PENDING / SUCCEEDED / WAITING / FAILED
     * @param errorKind RETRYABLE（自动重试）/ BUSINESS（等人处理）
     * @param lastError 错误码与说明（{@code 码: 说明}），不含个人信息
     * @param waitingFor 等待中的原因：REVIEW（发品审核）/ PRICE_APPROVAL（价格审批）/ STOCK（虚拟仓库存同步）
     */
    record FlowStepView(
            String step,
            int seq,
            String status,
            int attempt,
            String errorKind,
            String lastError,
            String waitingFor,
            Instant updatedAt) {}

    /**
     * @param status RUNNING / WAITING / FAILED / LISTED / ABORTED（发品被驳回，决定回到候选）
     * @param currentStep 下一个要做的步骤；完成后 DONE
     */
    record ListingView(
            long decisionId,
            long candidateId,
            String title,
            Money price,
            int stockCap,
            String status,
            String currentStep,
            String lastError,
            Instant nextRetryAt,
            Long sourceProductId,
            String submissionNo,
            Long productId,
            Long offerId,
            Long bindingId,
            Instant listedAt,
            long createdBy,
            Instant createdAt,
            List<FlowStepView> steps) {}

    /**
     * @param decidable 现在能否做决定（没有进行中的上架、不在观察期、候选通过硬过滤）
     * @param listingEnabled 开关 selection.enabled 与 selection.listing 都打开（否则只能观察 / 驳回）
     * @param gatewayEnabled 动作网关开关 agent.gateway 打开（「通过并上架」经网关提交；关闭时按钮置灰，AGW）
     * @param pendingInboxItemId 已提交「通过并上架」、在「待我处理」里等批准的条目（没有为空）
     */
    record CandidateWorkspace(
            CandidateDetailView detail,
            List<EvidenceView> evidence,
            List<SiblingView> siblings,
            ListingPreview preview,
            DecisionView lastDecision,
            ListingView listing,
            boolean decidable,
            boolean listingEnabled,
            boolean gatewayEnabled,
            Long pendingInboxItemId) {}

    /**
     * @param decision LIST / WATCH / REJECT
     * @param reasonCode REJECT 必填，见 {@link #REJECT_REASONS}
     * @param content LIST 必填（预览里确认的内容）
     * @param price LIST 必填（预览里确认的售价）
     * @param stockCap LIST 必填
     */
    record DecideCommand(
            long candidateId,
            String decision,
            String reasonCode,
            String note,
            ListingContent content,
            Money price,
            Integer stockCap,
            long operatorId) {}

    /**
     * @param decision 生效的决定；「通过并上架」进了收件箱待批准时为空（批准后才写决定）
     * @param listing 上架进度（同上）
     * @param submission 「通过并上架」经动作网关的提交结果（观察 / 驳回为空）
     */
    record DecisionResult(DecisionView decision, ListingView listing, GatewaySubmission submission) {

        public DecisionResult(DecisionView decision, ListingView listing) {
            this(decision, listing, null);
        }
    }

    /**
     * 经动作网关的提交结果（平台 SPI 计划 AGW）。
     *
     * @param status PENDING（进了「待我处理」，批准后生效）/ EXECUTED（策略为 L2 以上、限额内直接生效）/ SUGGESTED / SHADOWED
     * @param inboxItemId 收件箱条目 id
     */
    record GatewaySubmission(String status, Long inboxItemId, List<String> errors) {}

    /** @param content 可空：改上架内容后重进（只在发品提交被接受之前） */
    record RetryCommand(long decisionId, ListingContent content, long operatorId) {}
}
