package com.yuanyuan.trade.application.order;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.config.api.ExtAudience;
import com.yuanyuan.config.api.ExtDefinitionQueryApi;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.config.api.ExtValues;
import com.yuanyuan.trade.api.OrderTagApi;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.domain.PayStatus;
import com.yuanyuan.trade.infrastructure.OrderItemMapper;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.OrderTagMapper;
import com.yuanyuan.trade.infrastructure.OrderTagRow;
import com.yuanyuan.trade.infrastructure.ParentOrderMapper;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** {@link OrderTagApi} 实现（专题“模型扩展与打标”§5）。只改 tags 物化列，不动订单状态与版本。 */
@Service
class OrderTagService implements OrderTagApi {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String ACTIVE = "ACTIVE";
    static final String SYSTEM = "SYSTEM";

    private final OrderTagMapper tags;
    private final ParentOrderMapper parents;
    private final TradeOrderMapper orders;
    private final OrderItemMapper items;
    private final ExtDefinitionQueryApi defs;
    private final IdGenerator ids;
    private final Clock clock;
    private final TestOrderMarks testOrders;

    OrderTagService(
            OrderTagMapper tags,
            ParentOrderMapper parents,
            TradeOrderMapper orders,
            OrderItemMapper items,
            ExtDefinitionQueryApi defs,
            IdGenerator ids,
            Clock clock,
            TestOrderMarks testOrders) {
        this.testOrders = testOrders;
        this.tags = tags;
        this.parents = parents;
        this.orders = orders;
        this.items = items;
        this.defs = defs;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public void tag(
            String entityType,
            String entityNo,
            String code,
            String value,
            String source,
            String sourceRef,
            long operatorId) {
        requireEntity(entityType, entityNo);
        ExtDefinitionView d = defs.find(code).orElse(null);
        if (d == null || !d.writable()) {
            throw notAllowed("unknownCode");
        }
        if (!d.appliesTo(entityType)) {
            throw notAllowed("target");
        }
        if (!d.writableBy("SYSTEM".equals(source) ? "SYSTEM" : "OPS")) {
            throw notAllowed("writer");
        }
        String v = ExtValues.normalize(d, value);
        if (ExtAudience.TEST.equals(code)) {
            ParentOrderRow p = lockParent(entityType, entityNo);
            if (isTest(p)) {
                return;
            }
            List<TradeOrderRow> subs = subOrders(p.parentOrderNo);
            write(PARENT_ORDER, p.parentOrderNo, code, v, source, sourceRef, operatorId);
            subs.forEach(o -> write(ORDER, o.orderNo, code, v, source, sourceRef, operatorId));
            if (PayStatus.PAID.is(p.payStatus)) {
                testOrders.publishMarked(p, subs);
            }
            return;
        }
        if (find(entityType, entityNo, code) == null
                && tags.selectCount(new QueryWrapper<OrderTagRow>()
                                .eq("entity_type", entityType)
                                .eq("entity_no", entityNo)
                                .eq("status", ACTIVE))
                        >= ExtValues.MAX_PER_ENTITY) {
            throw notAllowed("limit");
        }
        write(entityType, entityNo, code, v, source, sourceRef, operatorId);
    }

    private void write(
            String entityType,
            String entityNo,
            String code,
            String v,
            String source,
            String sourceRef,
            long operatorId) {
        LocalDateTime now = now();
        OrderTagRow r = new OrderTagRow();
        r.id = ids.nextId();
        r.entityType = entityType;
        r.entityNo = entityNo;
        r.tagCode = code;
        r.value = v;
        r.source = source == null ? "OPS" : source;
        r.sourceRef = sourceRef == null ? "" : sourceRef;
        r.createdBy = operatorId;
        r.createdAt = now;
        r.updatedAt = now;
        tags.upsert(r);
        materialize(entityType, entityNo);
    }

    @Override
    @Transactional
    public void untag(String entityType, String entityNo, String code, long operatorId) {
        if (ExtAudience.TEST.equals(code)) {
            ParentOrderRow p = lockParent(entityType, entityNo);
            OrderTagRow t = find(PARENT_ORDER, p.parentOrderNo, code);
            if (t == null || !ACTIVE.equals(t.status)) {
                return;
            }
            // 下单时按测试商品打的标不能撤；付款后统计已按测试单处理，也不能再改回普通单
            if (SYSTEM.equals(t.source) || PayStatus.PAID.is(p.payStatus)) {
                throw notAllowed("testLocked");
            }
            revoke(PARENT_ORDER, p.parentOrderNo, code, operatorId);
            subOrders(p.parentOrderNo).forEach(o -> revoke(ORDER, o.orderNo, code, operatorId));
            return;
        }
        revoke(entityType, entityNo, code, operatorId);
    }

    private void revoke(String entityType, String entityNo, String code, long operatorId) {
        LocalDateTime now = now();
        int n = tags.update(
                null,
                new UpdateWrapper<OrderTagRow>()
                        .eq("entity_type", entityType)
                        .eq("entity_no", entityNo)
                        .eq("tag_code", code)
                        .eq("status", ACTIVE)
                        .set("status", "REVOKED")
                        .set("revoked_by", operatorId)
                        .set("revoked_at", now)
                        .set("updated_at", now));
        if (n > 0) {
            materialize(entityType, entityNo);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<OrderTagView> list(String entityType, String entityNo) {
        return tags
                .selectList(new QueryWrapper<OrderTagRow>()
                        .eq("entity_type", entityType)
                        .eq("entity_no", entityNo)
                        .orderByAsc("tag_code"))
                .stream()
                .map(t -> new OrderTagView(
                        t.entityType,
                        t.entityNo,
                        t.tagCode,
                        t.value,
                        t.source,
                        t.sourceRef,
                        t.status,
                        t.createdBy == null ? 0 : t.createdBy,
                        t.revokedBy,
                        t.updatedAt == null ? null : t.updatedAt.toInstant(ZoneOffset.UTC)))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public long countActiveByCode(String code) {
        return tags.selectCount(
                new QueryWrapper<OrderTagRow>().eq("tag_code", code).eq("status", ACTIVE));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isTestOrder(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            return false;
        }
        return tags.selectCount(new QueryWrapper<OrderTagRow>()
                        .in("entity_type", PARENT_ORDER, ORDER)
                        .eq("entity_no", orderNo)
                        .eq("tag_code", ExtAudience.TEST)
                        .eq("status", ACTIVE))
                > 0;
    }

    /** 锁父单行：与支付推进（UNPAID → PAID）互斥，谁先提交，另一方就能看到结果，不会既没带标又没冲回。 */
    private ParentOrderRow lockParent(String entityType, String entityNo) {
        String parentNo = entityNo;
        if (!PARENT_ORDER.equals(entityType)) {
            TradeOrderRow o = orders.selectOne(new QueryWrapper<TradeOrderRow>().eq("order_no", entityNo));
            parentNo = o == null ? null : o.parentOrderNo;
        }
        ParentOrderRow p = parentNo == null
                ? null
                : parents.selectOne(new QueryWrapper<ParentOrderRow>()
                        .eq("parent_order_no", parentNo)
                        .last("FOR UPDATE"));
        if (p == null) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
        return p;
    }

    private List<TradeOrderRow> subOrders(String parentOrderNo) {
        return orders.selectList(new QueryWrapper<TradeOrderRow>()
                .eq("parent_order_no", parentOrderNo)
                .orderByAsc("order_no"));
    }

    private static boolean isTest(ParentOrderRow p) {
        return ExtAudience.isTest(TradeJson.readStringMap(p.tags));
    }

    private void materialize(String entityType, String entityNo) {
        if (ORDER_ITEM.equals(entityType)) {
            return; // 订单行的 tags 是下单快照，不可改；追加标只在 order_tag
        }
        Map<String, String> active = new TreeMap<>();
        tags.selectList(new QueryWrapper<OrderTagRow>()
                        .eq("entity_type", entityType)
                        .eq("entity_no", entityNo)
                        .eq("status", ACTIVE))
                .forEach(t -> active.put(t.tagCode, t.value));
        String json = active.isEmpty() ? null : JSON.writeValueAsString(active);
        if (PARENT_ORDER.equals(entityType)) {
            parents.update(
                    null,
                    new UpdateWrapper<ParentOrderRow>()
                            .eq("parent_order_no", entityNo)
                            .set("tags", json));
        } else {
            orders.update(
                    null,
                    new UpdateWrapper<TradeOrderRow>().eq("order_no", entityNo).set("tags", json));
        }
    }

    private void requireEntity(String entityType, String entityNo) {
        boolean exists = switch (entityType) {
            case PARENT_ORDER ->
                parents.selectCount(new QueryWrapper<ParentOrderRow>().eq("parent_order_no", entityNo)) > 0;
            case ORDER -> orders.selectCount(new QueryWrapper<TradeOrderRow>().eq("order_no", entityNo)) > 0;
            case ORDER_ITEM ->
                entityNo.matches("\\d{1,19}")
                        && items.selectCount(new QueryWrapper<OrderItemRow>().eq("item_id", entityNo)) > 0;
            default -> throw notAllowed("target");
        };
        if (!exists) {
            throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
        }
    }

    private OrderTagRow find(String entityType, String entityNo, String code) {
        return tags.selectOne(new QueryWrapper<OrderTagRow>()
                .eq("entity_type", entityType)
                .eq("entity_no", entityNo)
                .eq("tag_code", code));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    private static BizException notAllowed(String variant) {
        return new BizException(
                TradeError.TRADE_ORDER_TAG_NOT_ALLOWED,
                MessageText.variant(TradeError.TRADE_ORDER_TAG_NOT_ALLOWED, variant));
    }
}
