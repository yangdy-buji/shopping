package com.yuanyuan.trade.application.order;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.trade.api.OrderBizCodeQueryApi;
import com.yuanyuan.trade.domain.BizCodes;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 订单业务身份查询（平台 SPI 计划 A3b，变更 platform-spi #14）：批量接口 {@link OrderBizCodeQueryApi} 与父单身份
 * {@link #parentBizCode(String)}（A4 发起支付处取父单身份用）。父单身份一律走 {@link BizCodes#commonAncestor}，与父单级事件同一份实现。
 */
@Service
public class OrderBizCodeService implements OrderBizCodeQueryApi {

    private final TradeOrderMapper orders;

    OrderBizCodeService(TradeOrderMapper orders) {
        this.orders = orders;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> bizCodesByOrderNos(Collection<String> orderNos) {
        if (orderNos == null || orderNos.isEmpty()) {
            return Map.of();
        }
        if (orderNos.size() > MAX_BATCH) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.bizCodeBatchTooLarge"));
        }
        Set<String> nos = new LinkedHashSet<>();
        for (String no : orderNos) {
            if (no != null && !no.isBlank()) {
                nos.add(no);
            }
        }
        if (nos.isEmpty()) {
            return Map.of();
        }
        List<TradeOrderRow> byOrderNo = orders.selectList(new QueryWrapper<TradeOrderRow>()
                .select("order_no", "parent_order_no", "biz_code")
                .in("order_no", nos));
        Set<String> rest = new LinkedHashSet<>(nos);
        byOrderNo.forEach(o -> rest.remove(o.orderNo));
        List<TradeOrderRow> byParent = rest.isEmpty()
                ? List.of()
                : orders.selectList(new QueryWrapper<TradeOrderRow>()
                        .select("order_no", "parent_order_no", "biz_code")
                        .in("parent_order_no", rest));
        return assemble(nos, byOrderNo, byParent);
    }

    /**
     * 父单身份：各子单身份的最近公共祖先（规则同父单级事件，变更 platform-spi #11）；父单没有子单时为空串。
     * A4 在 {@code CheckoutApplicationService} 发起支付处调用。
     */
    @Transactional(readOnly = true)
    public String parentBizCode(String parentOrderNo) {
        if (parentOrderNo == null || parentOrderNo.isBlank()) {
            return "";
        }
        List<TradeOrderRow> subs = orders.selectList(new QueryWrapper<TradeOrderRow>()
                .select("order_no", "parent_order_no", "biz_code")
                .eq("parent_order_no", parentOrderNo));
        return BizCodes.commonAncestor(subs.stream().map(o -> o.bizCode).toList());
    }

    /**
     * 组装结果（纯函数，便于单测）：子单号命中优先；其余按父单号取子单身份的公共祖先；都没命中的不返回。
     *
     * @param requested 去重后的订单号（保持入参顺序）
     * @param byOrderNo 按子单号查到的行
     * @param byParent 按父单号查到的子单行
     */
    static Map<String, String> assemble(
            Collection<String> requested, List<TradeOrderRow> byOrderNo, List<TradeOrderRow> byParent) {
        Map<String, String> child = new LinkedHashMap<>();
        byOrderNo.forEach(o -> child.put(o.orderNo, o.bizCode == null ? "" : o.bizCode));
        Map<String, List<String>> parents = new LinkedHashMap<>();
        byParent.forEach(o ->
                parents.computeIfAbsent(o.parentOrderNo, k -> new ArrayList<>()).add(o.bizCode));
        Map<String, String> out = new LinkedHashMap<>();
        for (String no : requested) {
            if (child.containsKey(no)) {
                out.put(no, child.get(no));
            } else if (parents.containsKey(no)) {
                out.put(no, BizCodes.commonAncestor(parents.get(no)));
            }
        }
        return out;
    }
}
