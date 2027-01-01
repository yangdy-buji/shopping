package com.yuanyuan.trade.domain;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.SplitGroup;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 拆单（交易“拆单（订单分组）”）：按 SELLER（10）→ FULFILLMENT_TYPE（20）→ DELIVERY_BY（35）→ WAREHOUSE（50）逐级细分；
 * BILLING（订阅二期）、SHIP_MODE（送装一体随服务类商品）、CARRIER_CONSTRAINT、HANDLING_TIER 一期内置规则恒不区分（变更 #81）。
 * 附属行（赠品、服务）跟随主商品行所在分组；赠品与主商品不同仓时单独成组（OWN_GROUP）。
 * groupKey = 各维度取值的确定性哈希（split_key），CONFIRM 与 SUBMIT 维度一致时相同。
 *
 * <p>链路位置：计价步骤 SplitStep（StepOrder 20）在 CONFIRM / SUBMIT 计价时用 previewSourcing 的预分配仓调用本类得到分组，
 * 供运费（按分组分摊）与税（按分组发货地）使用；营销给出赠品后 GiftStep（35）带上赠品的预演仓再调用一次，赠品与主商品不同仓时
 * 走下面的 OWN_GROUP 分支（iteration-4 #280）。落单时 OrderPlacementService 不重新拆单，只把 sourceAndLock 的实际分配仓与计价分组的仓
 * 逐行比对，不一致整单回滚并按 TRADE_PRICE_CHANGED / GROUP_CHANGED 让买家重新确认（变更 iteration-2 #86）。
 *
 * <p>纯函数、无副作用，相同输入恒得相同分组与 groupKey——这是 CONFIRM 快照与 SUBMIT 重算可比对、子单号可按 groupKey 幂等预生成的前提。
 *
 * <p>设计中的 SplitRule / AttachmentRule SPI 一期未抽出（#81），规则硬编码在 {@link #groupKey(SplitLine)}；
 * 设计的 SplitPlanValidator 不变式此处只校验“每行恰属一组”“组内单一卖家”和分组上限（{@code trade.split.max-groups}）。
 */
public final class SplitPlanner {

    public static final String STANDARD = "STANDARD";
    public static final String EXPEDITED = "EXPEDITED";
    /** 到店自提（cn-#144）：不是运费模板的服务级别，由会话里的自提选择决定，不能经 SET_SHIPPING 选。 */
    public static final String PICKUP = "PICKUP";

    /** 同城即时配送（cn-#170）：同自提，由会话选择决定，不能经 SET_SHIPPING 选。 */
    public static final String INSTANT = "INSTANT";

    public static final List<String> PHYSICAL_METHODS = List.of(STANDARD, EXPEDITED);

    private SplitPlanner() {}

    /** 从门店出货的配送方式（自提、即时配送）：不查运费模板、不按快递估算送达，也没有别的配送方式可选。 */
    public static boolean fromStore(String shippingMethod) {
        return PICKUP.equals(shippingMethod) || INSTANT.equals(shippingMethod);
    }

    /** 当前站点实物分组可选的配送方式：中国站只有标准配送（cn-#136），其他站点标准与加急。 */
    public static List<String> physicalMethods() {
        return physicalMethods(SiteContext.chinaSite());
    }

    static List<String> physicalMethods(boolean chinaSite) {
        return chinaSite ? List.of(STANDARD) : PHYSICAL_METHODS;
    }

    /**
     * @param warehouseId 实物行的发货仓（预演或实际分配；不可配送为空）
     * @param deliveryBy PLATFORM / SELLER；虚拟行为空
     * @param storeMethod 买家选了从门店出货时为 {@link #PICKUP} / {@link #INSTANT}，快递为空
     */
    public record SplitLine(
            String lineKey,
            ItemType itemType,
            String parentLineKey,
            long sellerId,
            FulfillmentType fulfillmentType,
            DeliveryBy deliveryBy,
            Long warehouseId,
            String shipFromZip,
            String shipFromState,
            boolean providerDelivery,
            String splitTag,
            String storeMethod) {

        /** 快递的构造。 */
        public SplitLine(
                String lineKey,
                ItemType itemType,
                String parentLineKey,
                long sellerId,
                FulfillmentType fulfillmentType,
                DeliveryBy deliveryBy,
                Long warehouseId,
                String shipFromZip,
                String shipFromState,
                boolean providerDelivery,
                String splitTag) {
            this(
                    lineKey,
                    itemType,
                    parentLineKey,
                    sellerId,
                    fulfillmentType,
                    deliveryBy,
                    warehouseId,
                    shipFromZip,
                    shipFromState,
                    providerDelivery,
                    splitTag,
                    null);
        }

        /** 不含按标签分组的构造。 */
        public SplitLine(
                String lineKey,
                ItemType itemType,
                String parentLineKey,
                long sellerId,
                FulfillmentType fulfillmentType,
                DeliveryBy deliveryBy,
                Long warehouseId,
                String shipFromZip,
                String shipFromState,
                boolean providerDelivery) {
            this(
                    lineKey,
                    itemType,
                    parentLineKey,
                    sellerId,
                    fulfillmentType,
                    deliveryBy,
                    warehouseId,
                    shipFromZip,
                    shipFromState,
                    providerDelivery,
                    null);
        }

        /** 不含服务方配送的构造。 */
        public SplitLine(
                String lineKey,
                ItemType itemType,
                String parentLineKey,
                long sellerId,
                FulfillmentType fulfillmentType,
                DeliveryBy deliveryBy,
                Long warehouseId,
                String shipFromZip,
                String shipFromState) {
            this(
                    lineKey,
                    itemType,
                    parentLineKey,
                    sellerId,
                    fulfillmentType,
                    deliveryBy,
                    warehouseId,
                    shipFromZip,
                    shipFromState,
                    false);
        }

        boolean physical() {
            return fulfillmentType == FulfillmentType.PHYSICAL;
        }
    }

    /** 不变式校验失败（程序缺陷或超过分组上限）。 */
    public static final class SplitInvariantException extends RuntimeException {
        public SplitInvariantException(String message) {
            super(message);
        }
    }

    /**
     * 把计价行分组为子单。
     *
     * @param lines 全部计价行（GOODS / GIFT / SERVICE），顺序决定分组顺序（LinkedHashMap 保序，影响运费尾差落点与子单展示顺序）
     * @param shippingByGroup 买家按分组选择的配送方式（groupKey → STANDARD / EXPEDITED）；缺失、非法或本站点不提供时取 STANDARD，虚拟分组为空
     * @param maxGroups 分组上限（sys_config {@code trade.split.max-groups}），超过抛 {@link SplitInvariantException}
     * @return 分组列表；每个分组以其第一条行（representative）的卖家、履约类型、仓与配送方作为分组属性
     * @throws SplitInvariantException 超过分组上限或违反不变式（属于程序缺陷，调用方拒绝下单）
     */
    public static List<SplitGroup> split(List<SplitLine> lines, Map<String, String> shippingByGroup, int maxGroups) {
        Map<String, SplitLine> byKey = new LinkedHashMap<>();
        lines.forEach(l -> byKey.put(l.lineKey(), l));
        Map<String, List<String>> members = new LinkedHashMap<>();
        Map<String, SplitLine> representative = new LinkedHashMap<>();
        // 主行先分组：GOODS 行，以及找不到主行的附属行（防御：主行已被删除时按自身维度成组，保证“每行恰属一组”）
        for (SplitLine l : lines) {
            if (l.itemType() != ItemType.GOODS && l.parentLineKey() != null && byKey.containsKey(l.parentLineKey())) {
                continue;
            }
            String key = groupKey(l);
            members.computeIfAbsent(key, k -> new ArrayList<>()).add(l.lineKey());
            representative.putIfAbsent(key, l);
        }
        // 附属行：服务行跟随主行；赠品行同仓跟随，否则单独成组
        for (SplitLine l : lines) {
            if (l.itemType() == ItemType.GOODS || l.parentLineKey() == null || !byKey.containsKey(l.parentLineKey())) {
                continue;
            }
            SplitLine parent = byKey.get(l.parentLineKey());
            // 服务行不占库存、没有发货仓（04-库存“赠品行与服务行”），安装 / 送装由履约按主商品的子单执行，所以总是跟随主行
            String key = groupKey(parent);
            // 赠品行由库存优先分到主商品所在仓；分不到（主仓赠品不足、另选了仓）时同包裹发不出，必须按赠品自己的仓单独成组
            // （OWN_GROUP，子单商品金额为 0，06-交易“拆单”附属行规则；专题 13-赠品“库存与履约”）。
            // 若赠品所在仓恰与另一主商品分组相同，groupKey 相同会自然并入该分组。
            if (l.itemType() == ItemType.GIFT
                    && parent.physical()
                    && !Objects.equals(l.warehouseId(), parent.warehouseId())) {
                key = groupKey(l);
                representative.putIfAbsent(key, l);
            }
            members.computeIfAbsent(key, k -> new ArrayList<>()).add(l.lineKey());
        }
        if (members.size() > maxGroups) {
            throw new SplitInvariantException("too many groups: " + members.size());
        }
        List<SplitGroup> groups = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : members.entrySet()) {
            SplitLine r = representative.get(e.getKey());
            String method = null;
            // 配送方式按分组选择而不是按商品（06-交易“拆单”配送方式）；只有实物分组有配送方式
            if (r.physical()) {
                String chosen = shippingByGroup == null ? null : shippingByGroup.get(e.getKey());
                method = r.storeMethod() != null
                        ? r.storeMethod()
                        : chosen != null && physicalMethods().contains(chosen) ? chosen : STANDARD;
            }
            groups.add(new SplitGroup(
                    e.getKey(),
                    r.sellerId(),
                    r.fulfillmentType(),
                    r.physical() ? r.warehouseId() : null,
                    r.physical() ? r.shipFromZip() : null,
                    r.physical() ? r.shipFromState() : null,
                    r.physical() ? r.deliveryBy() : null,
                    method,
                    List.copyOf(e.getValue())));
        }
        validate(groups, byKey);
        return groups;
    }

    /**
     * 分组键：SELLER + FULFILLMENT_TYPE，实物再加 DELIVERY_BY + WAREHOUSE（送装一体再加 SHIP_MODE），取 SHA-256 前 12 位。
     * 不含配送方式——换配送方式不会改变 groupKey，买家的选择才能按 groupKey 跨次计价保留；
     * 不可配送的实物行 warehouseId 为空（"WH=null"）会落在同一组，SplitStep 已对这类 GOODS 行发出阻断警告 UNDELIVERABLE，SUBMIT 时被拦截。
     */
    static String groupKey(SplitLine l) {
        String dims = "SELLER=" + l.sellerId() + "|FT=" + l.fulfillmentType()
                + (l.physical() ? "|DB=" + l.deliveryBy() + "|WH=" + l.warehouseId() : "")
                // 拆单维度 SHIP_MODE（iteration-5 #123）：只有服务方配送才追加，普通订单的 groupKey 不变
                + (l.providerDelivery() ? "|SM=PROVIDER_DELIVERY" : "")
                // 按标签分组（大件单独成组，专题“模型扩展与打标”§6）：只有命中才追加，普通订单的 groupKey 不变
                + (l.physical() && l.splitTag() != null ? "|TAG=" + l.splitTag() : "")
                // 到店自提、即时配送与快递是不同的子单（cn-#144、cn-#170）
                + (l.physical() && l.storeMethod() != null ? "|SM=" + l.storeMethod() : "");
        return "G" + Hashes.sha256Hex(dims).substring(0, 12);
    }

    private static void validate(List<SplitGroup> groups, Map<String, SplitLine> lines) {
        int assigned = groups.stream().mapToInt(g -> g.lineKeys().size()).sum();
        if (assigned != lines.size()) {
            throw new SplitInvariantException("every line must belong to exactly one group");
        }
        for (SplitGroup g : groups) {
            long sellers = g.lineKeys().stream()
                    .map(k -> lines.get(k).sellerId())
                    .distinct()
                    .count();
            if (sellers != 1) {
                throw new SplitInvariantException("group mixes sellers");
            }
        }
    }
}
