package com.yuanyuan.trade.api;

import com.yuanyuan.common.Quantity;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 限购规则（管理后台维护）与前台展示（交易“服务接口”PurchaseLimitApi；专题“防恶意占库存与限购”）。
 * 校验在计价 LIMIT_CHECK 步骤（只读），计数在提交时由 LimitCounter（Redis Lua）原子完成、与落单同事务（回滚时 afterCompletion 扣回）。
 * 调用方：web-admin（save / list）、web-buyer（getLimitView）。
 */
public interface PurchaseLimitApi {

    /** 新建（id 为空）或修改；写审计。返回规则 id。 */
    long save(PurchaseLimitCommand cmd);

    List<PurchaseLimitView> list(long sellerId, LimitScope scope, Long scopeId);

    /** 详情页“每人限购 N 件、还可买 M 件”；userId 为空只返回上限。 */
    Map<Long, LimitView> getLimitView(List<Long> offerIds, Long userId);

    /**
     * @param refundReturns 退款后是否返还额度
     * @param hot 热门商品（更严格的待支付配额）
     */
    record PurchaseLimitCommand(
            Long id,
            long sellerId,
            long operatorId,
            LimitScope scope,
            long scopeId,
            Quantity perOrderMax,
            Quantity perBuyerMax,
            LimitWindow window,
            Set<CountDimension> dimensions,
            boolean refundReturns,
            boolean hot,
            Instant startAt,
            Instant endAt,
            int priority) {}

    record PurchaseLimitView(
            long id,
            LimitScope scope,
            long scopeId,
            Quantity perOrderMax,
            Quantity perBuyerMax,
            LimitWindow window,
            boolean hot,
            String status) {}

    /** @param remaining userId 为空时为空 */
    record LimitView(long offerId, Quantity perOrderMax, Quantity perBuyerMax, Quantity remaining) {}
}
