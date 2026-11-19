package com.yuanyuan.selection.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * 选品流水线的查询（平台 SPI 计划 X2；设计变更 platform-spi #629）：当日推荐列表、候选详情、当天运行。后台页面在 X3。
 * 文案一律资源 key：报告状态 {@code SELECTION_REPORT_STATUS.<状态>}，过滤原因 {@code SELECTION_FILTER.<原因码>}，维度依据 {@code SELECTION_BASIS.*}。
 */
public interface SelectionQueryApi {

    /** 今天（洛杉矶业务日）的推荐列表。 */
    List<RecommendationView> today();

    /** 某个业务日的推荐列表：通过硬过滤、按名次，最多 sys_config {@code selection.recommend.daily-limit} 个。 */
    List<RecommendationView> list(LocalDate bizDate);

    /** 候选详情（含被淘汰的候选与原因）。 */
    Optional<CandidateDetailView> detail(long candidateId);

    /** 某个业务日的流水线运行。 */
    Optional<PipelineRunView> run(LocalDate bizDate);

    /**
     * 一维分数。
     *
     * @param basisKey 依据的资源 key
     * @param basisArgs 依据的参数（MessageFormat 的 {0}、{1}…）
     */
    record DimensionView(String code, BigDecimal score, BigDecimal weight, String basisKey, List<String> basisArgs) {}

    /**
     * @param reportStatus GENERATED / REUSED / NOT_GENERATED / NOT_REQUESTED
     * @param reportStatusKey 资源 key（「AI 报告未生成」等）
     * @param outlook AI 的前景判断（没有报告为空）
     * @param aiRecommendation AI 的建议 LIST / WATCH / SKIP（只是建议）
     */
    record RecommendationView(
            long candidateId,
            int rank,
            LocalDate bizDate,
            long topicId,
            String topicName,
            Long platformCategoryId,
            String title,
            String imageUrl,
            long supplierId,
            String extProductId,
            String extVariantId,
            Money sourceCost,
            Money shippingCost,
            Money landedCost,
            Money floorPrice,
            Money suggestedPrice,
            Money marginAmount,
            BigDecimal marginRate,
            BigDecimal total,
            BigDecimal confidence,
            int sourceCount,
            String scoreVersion,
            List<DimensionView> dimensions,
            String reportStatus,
            String reportStatusKey,
            String outlook,
            String aiRecommendation,
            List<String> notes) {}

    record FilterHitView(String code, String messageKey, String detail) {}

    /**
     * @param status PASSED / FILTERED / UNPRICED / DROPPED
     * @param costDetailJson 成本拆分、库存、物流方式、参数快照（JSON）
     * @param reportJson AI 分析报告（ProductAnalysis 的 JSON；没有为空）
     * @param verificationJson 代码校验（未核实的事实、AI 价格的毛利重算；没有为空）
     */
    record CandidateDetailView(
            long candidateId,
            long topicId,
            String topicName,
            String status,
            LocalDate lastBizDate,
            List<FilterHitView> filterHits,
            List<String> notes,
            String costDetailJson,
            Optional<RecommendationView> latest,
            Optional<String> reportJson,
            Optional<String> verificationJson) {}

    record PipelineRunView(
            LocalDate bizDate,
            String step,
            String status,
            String clusterMode,
            String scoreVersion,
            int signalCount,
            int topicCount,
            int candidateCount,
            int filteredCount,
            int recommendedCount,
            int reportCount,
            int attempts,
            String lastError,
            Instant startedAt,
            Instant finishedAt) {}
}
