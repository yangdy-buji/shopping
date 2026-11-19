package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.AdapterState;
import com.yuanyuan.spi.supply.SupplyReasons;
import java.math.BigDecimal;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 下单的续传状态（供应链页「submit 的checkpoint」）：{@code {"cp","cjOrderId","shipmentsId","payId","payable","logisticName","resumeCp","abnormal"}}，
 * 远小于 4 KB；不含收件信息与凭证（平台明文落库）。
 *
 * <p>checkpoint：NEW（未建单）→ ECHO（创单返回「已存在」，下一步查回显订单的状态决定从哪继续）→ CREATED（已建单）→ IN_CART（已加购）→
 * CONFIRMED（已确认，有 shipmentsId）→ PARENT_READY（已生成父单，有 payId 与应付）；INTERCEPTED（被 CJ 拦截，等平台工单「重试」后从 resumeCp 继续）。
 */
record CjState(
        String cp,
        String cjOrderId,
        String shipmentsId,
        String payId,
        BigDecimal payable,
        String logisticName,
        String resumeCp,
        String abnormal) {

    static final String NEW = "NEW";
    static final String ECHO = "ECHO";
    static final String CREATED = "CREATED";
    static final String IN_CART = "IN_CART";
    static final String CONFIRMED = "CONFIRMED";
    static final String PARENT_READY = "PARENT_READY";
    static final String INTERCEPTED = "INTERCEPTED";

    static final CjState INITIAL = new CjState(NEW, null, null, null, null, null, null, null);

    static CjState of(AdapterState s) {
        if (s == null || s.isEmpty()) {
            return INITIAL;
        }
        JsonNode n;
        try {
            n = CjCodec.parse(s.json());
        } catch (RuntimeException e) {
            throw SpiException.invalidRequest(SupplyReasons.ADAPTER_STATE_INVALID, "cj adapter state is not JSON");
        }
        String cp = CjCodec.text(n, "cp", NEW);
        if (!java.util.Set.of(NEW, ECHO, CREATED, IN_CART, CONFIRMED, PARENT_READY, INTERCEPTED)
                .contains(cp)) {
            throw SpiException.invalidRequest(SupplyReasons.ADAPTER_STATE_INVALID, "unknown cj checkpoint " + cp);
        }
        return new CjState(
                cp,
                CjCodec.text(n, "cjOrderId"),
                CjCodec.text(n, "shipmentsId"),
                CjCodec.text(n, "payId"),
                CjCodec.decimal(n, "payable"),
                CjCodec.text(n, "logisticName"),
                CjCodec.text(n, "resumeCp"),
                CjCodec.text(n, "abnormal"));
    }

    AdapterState toAdapterState() {
        ObjectNode n = CjCodec.object().put("cp", cp);
        putIf(n, "cjOrderId", cjOrderId);
        putIf(n, "shipmentsId", shipmentsId);
        putIf(n, "payId", payId);
        if (payable != null) {
            n.put("payable", payable.toPlainString());
        }
        putIf(n, "logisticName", logisticName);
        putIf(n, "resumeCp", resumeCp);
        putIf(n, "abnormal", abnormal);
        return AdapterState.of(CjCodec.write(n));
    }

    private static void putIf(ObjectNode n, String k, String v) {
        if (v != null) {
            n.put(k, v);
        }
    }

    CjState at(String newCp) {
        return new CjState(newCp, cjOrderId, shipmentsId, payId, payable, logisticName, resumeCp, abnormal);
    }

    CjState withOrder(String id) {
        return new CjState(cp, id, shipmentsId, payId, payable, logisticName, resumeCp, abnormal);
    }

    CjState withShipments(String id) {
        return new CjState(cp, cjOrderId, id, payId, payable, logisticName, resumeCp, abnormal);
    }

    CjState withParent(String newPayId, BigDecimal newPayable) {
        return new CjState(cp, cjOrderId, shipmentsId, newPayId, newPayable, logisticName, resumeCp, abnormal);
    }

    CjState withLogistic(String name) {
        return new CjState(cp, cjOrderId, shipmentsId, payId, payable, name, resumeCp, abnormal);
    }

    CjState intercepted(String resume, String abnormalSubType) {
        return new CjState(INTERCEPTED, cjOrderId, shipmentsId, payId, payable, logisticName, resume, abnormalSubType);
    }
}
