package com.yuanyuan.trade.domain;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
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
 */
public final class SplitPlanner {

    public static final String STANDARD = "STANDARD";
    public static final String EXPEDITED = "EXPEDITED";
    public static final List<String> PHYSICAL_METHODS = List.of(STANDARD, EXPEDITED);

    private SplitPlanner() {}

    /**
     * @param warehouseId 实物行的发货仓（预演或实际分配；不可配送为空）
     * @param deliveryBy PLATFORM / SELLER；虚拟行为空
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
            String shipFromState) {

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

    public static List<SplitGroup> split(List<SplitLine> lines, Map<String, String> shippingByGroup, int maxGroups) {
        Map<String, SplitLine> byKey = new LinkedHashMap<>();
        lines.forEach(l -> byKey.put(l.lineKey(), l));
        Map<String, List<String>> members = new LinkedHashMap<>();
        Map<String, SplitLine> representative = new LinkedHashMap<>();
        // 主行先分组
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
            String key = groupKey(parent);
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
            if (r.physical()) {
                String chosen = shippingByGroup == null ? null : shippingByGroup.get(e.getKey());
                method = chosen != null && PHYSICAL_METHODS.contains(chosen) ? chosen : STANDARD;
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

    static String groupKey(SplitLine l) {
        String dims = "SELLER=" + l.sellerId() + "|FT=" + l.fulfillmentType()
                + (l.physical() ? "|DB=" + l.deliveryBy() + "|WH=" + l.warehouseId() : "");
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
