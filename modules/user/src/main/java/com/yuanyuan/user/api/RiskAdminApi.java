package com.yuanyuan.user.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.user.api.RiskApi.BlockType;
import com.yuanyuan.user.api.RiskApi.RiskScene;
import com.yuanyuan.user.api.RiskApi.RiskVerdict;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 风控管理（调用方：web-admin“用户与风控”，权限 {@link Permissions#RISK_MANAGE}）。写操作与审计（operation_log）同一事务。
 * 设计中的 {@code JsonNode} 改为 {@code Map<String, Object>}（api 不依赖 Jackson，同 iteration-2 #16）；
 * 追加 {@link #listConfigs()}（设计只有 updateConfig，后台无法读取当前值）。见设计变更 #73。
 */
public interface RiskAdminApi {

    /** 已存在生效中的同值记录时返回其 id（幂等）；已移除的同值记录重新激活。rawValue 格式见 {@link BlockType}。 */
    Long addBlock(AddBlockCommand command);

    /** 已移除的再移除无副作用。 */
    void removeBlock(Long blockId, Long operatorId, String reason);

    /** type 为空时列出全部类型；只列未移除的（含已到期的，view.expired 标出）。 */
    PageResult<BlockView> listBlocks(BlockType type, PageQuery page);

    /**
     * 更新阈值（热生效，各实例本地缓存最长 30 秒）。已登记的键：
     * <ul>
     *   <li>{@code velocity.{RiskScene}}：{@code {"rules":[{"dim":"IP","window":"1h","challengeAt":20,"blockAt":null}]}}，
     *       dim 为 IP / DEVICE / ACCOUNT / ADDRESS / CARD，window 为 1m / 10m / 1h / 24h；窗口内计数超过 challengeAt 返回 CHALLENGE、
     *       超过 blockAt 返回 BLOCK（两者至少一个）</li>
     *   <li>{@code assess.timeout-ms}：{@code {"value":150}}，assess 超时按 ALLOW 降级的阈值（10–2000）</li>
     * </ul>
     * 未登记的键或格式不对抛 RISK_CONFIG_INVALID。
     */
    void updateConfig(String key, Map<String, Object> value, Long operatorId);

    /** 全部已登记的键与当前值（表中无记录时给出代码默认值，defaultValue = true）。 */
    List<RiskConfigView> listConfigs();

    PageResult<RiskDecisionView> listDecisions(RiskDecisionQuery query, PageQuery page);

    /** 买家退款风险与滥用名单状态（管理后台售后与风控查看；迭代 3 切片 3 追加，变更 iteration-3 #85）。 */
    default RiskApi.RefundRiskView refundRisk(long buyerId) {
        throw new UnsupportedOperationException("not implemented");
    }

    /**
     * 客服解除（CLEARED，只豁免此刻之前的记录）或手工列入（LISTED）退款滥用名单，NONE 恢复自动判定；与审计同一事务（risk:refund-abuse:update）。
     */
    default RiskApi.RefundRiskView setRefundAbuse(SetRefundAbuseCommand cmd) {
        throw new UnsupportedOperationException("not implemented");
    }

    /** @param status NONE / CLEARED / LISTED */
    record SetRefundAbuseCommand(String requestId, long buyerId, String status, String reason, Long operatorId) {}

    /** @param expiresAt 为空表示长期有效 */
    record AddBlockCommand(
            String requestId, BlockType type, String rawValue, String reason, Instant expiresAt, Long operatorId) {}

    record BlockView(
            Long id,
            BlockType type,
            String valueDisplay,
            String reason,
            String source,
            Instant expiresAt,
            boolean expired,
            Long createdBy,
            Instant createdAt) {}

    record RiskConfigView(
            String key, Map<String, Object> value, boolean defaultValue, Long updatedBy, Instant updatedAt) {}

    record RiskDecisionQuery(RiskScene scene, RiskVerdict verdict, String actorId, Instant from, Instant to) {}

    /** ipMasked 为掩码后的 IP（判定记录库中存原值，只在后台以掩码展示）。 */
    record RiskDecisionView(
            Long id,
            RiskScene scene,
            String actorType,
            String actorId,
            RiskVerdict verdict,
            List<String> reasons,
            int score,
            String ipMasked,
            String bizNo,
            Boolean challengePassed,
            Instant createdAt) {}
}
