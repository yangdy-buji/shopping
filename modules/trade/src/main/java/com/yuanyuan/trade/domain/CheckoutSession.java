package com.yuanyuan.trade.domain;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.trade.api.CheckoutSource;
import com.yuanyuan.trade.api.CouponMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 结算会话（专题“结算页与购物车组件化协议”§3）：只保存买家的选择（输入），价格、运费、优惠、税每次重新计算。存 Redis
 * trade:checkout:session:{sid}，30 分钟，活动续期。
 *
 * @param sourceRef 再次购买为原订单号，其余为空
 * @param currentToken 最近一次计算签发的 submitToken（同一会话只保留最新的，旧的作废）
 */
public record CheckoutSession(
        String sid,
        long userId,
        CheckoutSource source,
        String sourceRef,
        long version,
        Input input,
        String currentToken,
        String deviceId,
        Instant createdAt,
        Instant expireAt) {

    public CheckoutSession withInput(Input next, long nextVersion) {
        return new CheckoutSession(
                sid, userId, source, sourceRef, nextVersion, next, currentToken, deviceId, createdAt, expireAt);
    }

    public CheckoutSession withToken(String token, Instant newExpireAt) {
        return new CheckoutSession(
                sid, userId, source, sourceRef, version, input, token, deviceId, createdAt, newExpireAt);
    }

    /**
     * 买家选择（不可变，处理器返回新实例）。迭代 3 起支持选券（专题 §3：商品券与运费券两个槽位，MANUAL 时生效）；赠品、服务、时段随后续迭代。
     *
     * @param shippingByGroup 分组键 → STANDARD / EXPEDITED
     * @param itemCouponId 商品券槽位（couponMode = MANUAL 时生效；为空表示该槽位不用券）
     * @param shippingCouponId 运费券槽位（同上）
     */
    public record Input(
            List<LineInput> lines,
            Long addressId,
            Map<String, String> shippingByGroup,
            CouponMode couponMode,
            List<String> promoCodes,
            Map<String, String> orderAttrs,
            Map<String, Map<String, String>> groupAttrs,
            Long itemCouponId,
            Long shippingCouponId) {

        /** 迭代 2 的构造（无券槽位）；Redis 中的旧会话反序列化后槽位为空。 */
        public Input(
                List<LineInput> lines,
                Long addressId,
                Map<String, String> shippingByGroup,
                CouponMode couponMode,
                List<String> promoCodes,
                Map<String, String> orderAttrs,
                Map<String, Map<String, String>> groupAttrs) {
            this(lines, addressId, shippingByGroup, couponMode, promoCodes, orderAttrs, groupAttrs, null, null);
        }

        /** 选券：mode 为 MANUAL 时用两个槽位，AUTO / NONE 清空槽位。 */
        public Input withCoupons(CouponMode mode, Long itemCoupon, Long shippingCoupon) {
            boolean manual = mode == CouponMode.MANUAL;
            return new Input(
                    lines,
                    addressId,
                    shippingByGroup,
                    mode,
                    promoCodes,
                    orderAttrs,
                    groupAttrs,
                    manual ? itemCoupon : null,
                    manual ? shippingCoupon : null);
        }

        public Optional<LineInput> line(String lineKey) {
            return lines.stream().filter(l -> l.lineKey().equals(lineKey)).findFirst();
        }

        public Input withLines(List<LineInput> next) {
            return new Input(
                    List.copyOf(next),
                    addressId,
                    shippingByGroup,
                    couponMode,
                    promoCodes,
                    orderAttrs,
                    groupAttrs,
                    itemCouponId,
                    shippingCouponId);
        }

        public Input withAddress(Long next) {
            return new Input(
                    lines,
                    next,
                    shippingByGroup,
                    couponMode,
                    promoCodes,
                    orderAttrs,
                    groupAttrs,
                    itemCouponId,
                    shippingCouponId);
        }

        public Input withShipping(String groupKey, String method) {
            Map<String, String> m = new LinkedHashMap<>(shippingByGroup);
            m.put(groupKey, method);
            return new Input(
                    lines,
                    addressId,
                    m,
                    couponMode,
                    promoCodes,
                    orderAttrs,
                    groupAttrs,
                    itemCouponId,
                    shippingCouponId);
        }

        public Input withShippingMap(Map<String, String> m) {
            return new Input(
                    lines,
                    addressId,
                    Map.copyOf(m),
                    couponMode,
                    promoCodes,
                    orderAttrs,
                    groupAttrs,
                    itemCouponId,
                    shippingCouponId);
        }

        public Input withPromoCodes(List<String> codes) {
            return new Input(
                    lines,
                    addressId,
                    shippingByGroup,
                    couponMode,
                    List.copyOf(codes),
                    orderAttrs,
                    groupAttrs,
                    itemCouponId,
                    shippingCouponId);
        }

        public Input withAttrs(Map<String, String> order, Map<String, Map<String, String>> group) {
            return new Input(
                    lines,
                    addressId,
                    shippingByGroup,
                    couponMode,
                    promoCodes,
                    order,
                    group,
                    itemCouponId,
                    shippingCouponId);
        }

        public List<LineInput> mutableLines() {
            return new ArrayList<>(lines);
        }
    }

    /** @param cartItemId FROM_CART 时的来源行 */
    public record LineInput(
            String lineKey,
            long offerId,
            Long planId,
            Quantity quantity,
            List<Long> optionalServiceOfferIds,
            Map<String, String> extAttrs,
            Long cartItemId) {

        public LineInput withQuantity(Quantity q) {
            return new LineInput(lineKey, offerId, planId, q, optionalServiceOfferIds, extAttrs, cartItemId);
        }

        public LineInput withOffer(long offer) {
            return new LineInput(lineKey, offer, planId, quantity, optionalServiceOfferIds, extAttrs, cartItemId);
        }
    }
}
