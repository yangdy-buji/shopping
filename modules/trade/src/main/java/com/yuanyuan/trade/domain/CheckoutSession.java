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
 * <p>链路位置：购物车（勾选行）/ 立即购买 → <b>结算会话</b>（createSession 复制行快照，之后购物车变化不影响会话）→ 每次
 * getSession / applyActions 按 {@link Input} 走 CONFIRM 计价 → submit（SUBMIT 计价 + 落单）→ 支付。
 *
 * <p>并发：{@code version} 是乐观锁版本。applyActions 带 expectVersion，处理器在内存里生成新 Input，CheckoutStore.save 用 Lua
 * 比较版本后写回，不一致返回 CHECKOUT_VERSION_CONFLICT 与最新结果（专题 09 §4.3、§7）；同批操作全部成功才写回（原子）。
 * {@code currentToken} 让同一会话只有最新一次计算签发的 submitToken 可用于提交，防止买家用旧页面上的旧价格下单。
 *
 * <p>为什么只存输入不存金额：价格、活动、库存随时变化，金额以“每次重算”为准，计价快照只用于提交时比对（06-交易“结算会话与试算”）。
 *
 * @param version 会话版本，每次成功的 applyActions + 1（getSession 刷新不加）
 * @param deviceId 创建会话时的设备标识（限购与待付款配额的设备维度、营销防薅），计数时只用其哈希
 * @param expireAt 会话过期时间，每次写回时续期 30 分钟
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
     * @param instant 选了同城即时配送；门店每次计价按地址重新选，不存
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
            Long shippingCouponId,
            Map<String, SlotHold> slotHolds,
            PickupChoice pickup,
            Boolean instant) {

        /** 即时配送之前的构造；Redis 中的旧会话反序列化后 instant 为空，即没选。 */
        public Input(
                List<LineInput> lines,
                Long addressId,
                Map<String, String> shippingByGroup,
                CouponMode couponMode,
                List<String> promoCodes,
                Map<String, String> orderAttrs,
                Map<String, Map<String, String>> groupAttrs,
                Long itemCouponId,
                Long shippingCouponId,
                Map<String, SlotHold> slotHolds,
                PickupChoice pickup) {
            this(
                    lines,
                    addressId,
                    shippingByGroup,
                    couponMode,
                    promoCodes,
                    orderAttrs,
                    groupAttrs,
                    itemCouponId,
                    shippingCouponId,
                    slotHolds,
                    pickup,
                    null);
        }

        /** 门店自提之前的构造；Redis 中的旧会话反序列化后 pickup 为空，即快递。 */
        public Input(
                List<LineInput> lines,
                Long addressId,
                Map<String, String> shippingByGroup,
                CouponMode couponMode,
                List<String> promoCodes,
                Map<String, String> orderAttrs,
                Map<String, Map<String, String>> groupAttrs,
                Long itemCouponId,
                Long shippingCouponId,
                Map<String, SlotHold> slotHolds) {
            this(
                    lines,
                    addressId,
                    shippingByGroup,
                    couponMode,
                    promoCodes,
                    orderAttrs,
                    groupAttrs,
                    itemCouponId,
                    shippingCouponId,
                    slotHolds,
                    null);
        }

        /** 迭代 6 之前的构造（无时段占用）；Redis 中的旧会话反序列化后 slotHolds 为空。 */
        public Input(
                List<LineInput> lines,
                Long addressId,
                Map<String, String> shippingByGroup,
                CouponMode couponMode,
                List<String> promoCodes,
                Map<String, String> orderAttrs,
                Map<String, Map<String, String>> groupAttrs,
                Long itemCouponId,
                Long shippingCouponId) {
            this(
                    lines,
                    addressId,
                    shippingByGroup,
                    couponMode,
                    promoCodes,
                    orderAttrs,
                    groupAttrs,
                    itemCouponId,
                    shippingCouponId,
                    null);
        }

        /** 服务行键 → 时段占用（空安全）。 */
        public Map<String, SlotHold> holds() {
            return slotHolds == null ? Map.of() : slotHolds;
        }

        public Input withSlotHolds(Map<String, SlotHold> next) {
            return new Input(
                    lines,
                    addressId,
                    shippingByGroup,
                    couponMode,
                    promoCodes,
                    orderAttrs,
                    groupAttrs,
                    itemCouponId,
                    shippingCouponId,
                    Map.copyOf(next),
                    pickup,
                    instant);
        }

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
                    manual ? shippingCoupon : null,
                    slotHolds,
                    pickup,
                    instant);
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
                    shippingCouponId,
                    slotHolds,
                    pickup,
                    instant);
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
                    shippingCouponId,
                    slotHolds,
                    pickup,
                    instant);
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
                    shippingCouponId,
                    slotHolds,
                    pickup,
                    instant);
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
                    shippingCouponId,
                    slotHolds,
                    pickup,
                    instant);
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
                    shippingCouponId,
                    slotHolds,
                    pickup,
                    instant);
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
                    shippingCouponId,
                    slotHolds,
                    pickup,
                    instant);
        }

        public Input withPickup(PickupChoice next) {
            return new Input(
                    lines,
                    addressId,
                    shippingByGroup,
                    couponMode,
                    promoCodes,
                    orderAttrs,
                    groupAttrs,
                    itemCouponId,
                    shippingCouponId,
                    slotHolds,
                    next,
                    instant);
        }

        public Input withInstant(boolean next) {
            return new Input(
                    lines,
                    addressId,
                    shippingByGroup,
                    couponMode,
                    promoCodes,
                    orderAttrs,
                    groupAttrs,
                    itemCouponId,
                    shippingCouponId,
                    slotHolds,
                    pickup,
                    next);
        }

        /** 买家当前选了同城即时配送（cn-#170）；与自提互斥。 */
        public boolean instantChosen() {
            return Boolean.TRUE.equals(instant);
        }

        /** 买家当前选了到店自提时的选择，否则为空。 */
        public PickupChoice activePickup() {
            return pickup != null && pickup.active() ? pickup : null;
        }

        public List<LineInput> mutableLines() {
            return new ArrayList<>(lines);
        }
    }

    /**
     * 到店自提的选择（cn-#144）。按卖家保存而不是按分组：换成自提会换仓、换分组键。切回快递时 active = false，门店与取货人留着，再选自提不用重填。
     *
     * @param name 取货人；为空取当前收货地址的
     */
    public record PickupChoice(boolean active, long sellerId, long storeId, String name, String phone) {
        @Override
        public String toString() {
            return "PickupChoice[active=" + active + ", sellerId=" + sellerId + ", storeId=" + storeId + "]";
        }
    }

    /**
     * 送装一体服务行选中的上门时段（专题 09 §3 slotHolds）。holdNo 是履约占用号，提交时用 sid + 服务行键续期到 pay_deadline。
     *
     * @param expireAt 占用到期时间（默认 15 分钟）
     */
    public record SlotHold(String serviceLineKey, long slotId, String holdNo, Instant expireAt) {}

    /**
     * 一条结算行（买家输入，不含价格）。
     *
     * @param lineKey 计价行键：购物车结算沿用购物车行键，立即购买为 offer + 方案 + 属性的确定性键；也是订单行 line_key 与税务 lineRef
     * @param cartItemId FROM_CART 时的来源行（落单后写入 OrderCreated，购物车据此只删本次结算的行）
     */
    public record LineInput(
            String lineKey,
            long offerId,
            Long planId,
            Quantity quantity,
            List<Long> optionalServiceOfferIds,
            Map<String, String> extAttrs,
            Long cartItemId) {

        public LineInput withExtAttrs(Map<String, String> attrs) {
            return new LineInput(lineKey, offerId, planId, quantity, optionalServiceOfferIds, attrs, cartItemId);
        }

        public LineInput withQuantity(Quantity q) {
            return new LineInput(lineKey, offerId, planId, q, optionalServiceOfferIds, extAttrs, cartItemId);
        }

        public LineInput withOffer(long offer) {
            return new LineInput(lineKey, offer, planId, quantity, optionalServiceOfferIds, extAttrs, cartItemId);
        }

        public LineInput withServices(List<Long> ids) {
            return new LineInput(lineKey, offerId, planId, quantity, List.copyOf(ids), extAttrs, cartItemId);
        }

        /** 已勾选的可选服务（空安全）。 */
        public List<Long> services() {
            return optionalServiceOfferIds == null ? List.of() : optionalServiceOfferIds;
        }
    }
}
