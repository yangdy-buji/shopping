package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.SupplyReasons;
import com.yuanyuan.spi.supply.TrackingPort;
import com.yuanyuan.spi.supply.TrackingStatus;
import com.yuanyuan.spi.supply.TrackingView;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;

/**
 * 轨迹：先经 {@code logistic/getOrderTrackHistory} 看该运单号是否已被替换（CJ 换了运单号时返回 currentTrackNumber），被替换的查新号；再
 * {@code logistic/trackInfo} 取状态。返回视图的 trackingNo 是当前（可能是新的）运单号。
 */
final class CjTrackingPort implements TrackingPort {

    private final CjHttp http;

    CjTrackingPort(CjHttp http) {
        this.http = http;
    }

    @Override
    public TrackingView track(CallContext ctx, SupplierOrderRef ref, String trackingNo) {
        CjHttp.Session s = http.session(ctx);
        String current = currentTrackingNo(s, trackingNo);
        JsonNode d = s.require(
                s.get("trackInfo", "logistic/trackInfo", CjHttp.query("trackNumber", current), 0, false),
                "trackInfo",
                false);
        JsonNode t = CjCodec.list(d).stream()
                .filter(x -> current.equals(CjCodec.text(x, "trackingNumber")))
                .findFirst()
                .orElseThrow(() -> SpiException.invalidRequest(SupplyReasons.NOT_FOUND, "cj tracking not found"));
        String raw = CjCodec.text(t, "trackingStatus", "");
        TrackingStatus status = status(raw);
        return new TrackingView(
                current,
                CjCodec.text(t, "lastMileCarrier", CjCodec.text(t, "logisticName", "")),
                status,
                raw,
                List.of(),
                status == TrackingStatus.DELIVERED ? CjCodec.instant(CjCodec.text(t, "deliveryTime")) : null);
    }

    /** 被替换的运单号 → 当前运单号（没被替换或查不到原样返回）。 */
    static String currentTrackingNo(CjHttp.Session s, String trackingNo) {
        var body = CjCodec.object();
        body.putArray("trackNumbers").add(trackingNo);
        CjHttp.CjResponse r = s.post("getOrderTrackHistory", "logistic/getOrderTrackHistory", body, 0, false);
        if (!r.ok()) {
            return trackingNo;
        }
        for (JsonNode h : CjCodec.list(r.data())) {
            if (trackingNo.equals(CjCodec.text(h, "trackNumber"))) {
                String cur = CjCodec.text(h, "currentTrackNumber");
                return cur == null ? trackingNo : cur;
            }
        }
        return trackingNo;
    }

    static TrackingStatus status(String raw) {
        String s = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
        if (s.contains("DELIVERED") || s.equals("4")) {
            return TrackingStatus.DELIVERED;
        }
        if (s.contains("OUT_FOR_DELIVERY") || s.contains("OUT FOR DELIVERY")) {
            return TrackingStatus.OUT_FOR_DELIVERY;
        }
        if (s.contains("TRANSIT") || s.equals("2") || s.equals("3")) {
            return TrackingStatus.IN_TRANSIT;
        }
        if (s.contains("RETURN")) {
            return TrackingStatus.RETURNED;
        }
        if (s.contains("EXCEPTION") || s.contains("FAIL")) {
            return TrackingStatus.EXCEPTION;
        }
        if (s.contains("PRE") || s.contains("INFO") || s.equals("1")) {
            return TrackingStatus.PRE_TRANSIT;
        }
        return TrackingStatus.UNKNOWN;
    }
}
