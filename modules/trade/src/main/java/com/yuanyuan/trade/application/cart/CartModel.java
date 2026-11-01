package com.yuanyuan.trade.application.cart;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.trade.domain.TradeKeys;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 购物车的内存模型（登录购物车与游客购物车共用）：一批操作在内存中按顺序执行，全部成功后由对应的存储一次写回
 * （登录：本地事务内按差异增删改 cart_item 并 version + 1；游客：Redis 比较 version 后写回）。
 */
public final class CartModel {

    /** 购物车行；登录购物车 lineKey = cart_item_id 的字符串，游客为 offerId-planId-serviceKey-attrKey。 */
    public static final class Line {
        public String lineKey;
        public long cartItemId;
        public long offerId;
        public long productId;
        public long sellerId;
        public long planId;
        public List<Long> serviceOfferIds = List.of();
        public String serviceKey = "";
        public Map<String, String> extAttrs = Map.of();
        public String attrKey = "";
        public Quantity quantity;
        public boolean selected = true;
        public Money addPrice;
        public Instant createdAt;

        public Line copy() {
            Line c = new Line();
            c.lineKey = lineKey;
            c.cartItemId = cartItemId;
            c.offerId = offerId;
            c.productId = productId;
            c.sellerId = sellerId;
            c.planId = planId;
            c.serviceOfferIds = serviceOfferIds;
            c.serviceKey = serviceKey;
            c.extAttrs = extAttrs;
            c.attrKey = attrKey;
            c.quantity = quantity;
            c.selected = selected;
            c.addPrice = addPrice;
            c.createdAt = createdAt;
            return c;
        }

        /** 行身份：offer + 方案 + 服务组合 + 扩展参数组合。 */
        public boolean sameIdentity(long offer, long plan, String svc, String attr) {
            return offerId == offer
                    && planId == plan
                    && Objects.equals(serviceKey, svc)
                    && Objects.equals(attrKey, attr);
        }
    }

    public long version;
    public final List<Line> lines = new ArrayList<>();
    public Map<String, String> cartAttrs = new LinkedHashMap<>();
    public Map<String, Map<String, String>> sellerAttrs = new LinkedHashMap<>();

    public CartModel copy() {
        CartModel c = new CartModel();
        c.version = version;
        lines.forEach(l -> c.lines.add(l.copy()));
        c.cartAttrs = new LinkedHashMap<>(cartAttrs);
        sellerAttrs.forEach((k, v) -> c.sellerAttrs.put(k, new LinkedHashMap<>(v)));
        return c;
    }

    public Optional<Line> line(String lineKey) {
        return lines.stream().filter(l -> l.lineKey.equals(lineKey)).findFirst();
    }

    public Optional<Line> find(long offerId, long planId, String serviceKey, String attrKey) {
        return lines.stream()
                .filter(l -> l.sameIdentity(offerId, planId, serviceKey, attrKey))
                .findFirst();
    }

    /** 游客行键（登录购物车落库后改为 cart_item_id）。 */
    public static String guestKey(Line l) {
        return TradeKeys.guestLineKey(l.offerId, l.planId, l.serviceKey, l.attrKey);
    }
}
