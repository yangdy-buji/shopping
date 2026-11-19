package com.yuanyuan.plugin.supplymanual;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.AdapterState;
import com.yuanyuan.spi.supply.SupplyReasons;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 人工供应商的续传状态：扁平 JSON 对象，键与值都是字符串（平台 {@code ManualFulfillmentService} 写入同一格式，两边各写一份，见包的 CLAUDE.md）。
 *
 * <ul>
 *   <li>{@code {"stage":"WAITING_OPERATOR"}}：已出现在后台工作台，等运营接单（包第一次提交时返回）；
 *   <li>{@code {"stage":"ACCEPTED_BY_OPERATOR","extOrderId":"…","actualTotal":"12.34","currency":"USD"}}：运营已接单并录入实付；
 *   <li>{@code {"stage":"REJECTED_BY_OPERATOR","reasonCode":"OUT_OF_STOCK"}}：运营录入供应商拒单。
 * </ul>
 *
 * <p>平台写入前校验 {@code extOrderId} 只含 {@code [A-Za-z0-9._-]}、金额为数字、原因码为 {@code RejectReasonCode} 名称，所以这里按简单正则解析即可；
 * 解析不了一律视为请求非法（{@code ADAPTER_STATE_INVALID}）。
 */
final class ManualState {

    static final String STAGE = "stage";
    static final String WAITING_OPERATOR = "WAITING_OPERATOR";
    static final String ACCEPTED_BY_OPERATOR = "ACCEPTED_BY_OPERATOR";
    static final String REJECTED_BY_OPERATOR = "REJECTED_BY_OPERATOR";
    static final String EXT_ORDER_ID = "extOrderId";
    static final String ACTUAL_TOTAL = "actualTotal";
    static final String CURRENCY = "currency";
    static final String REASON_CODE = "reasonCode";

    private static final Pattern OBJECT = Pattern.compile("^\\s*\\{(.*)}\\s*$", Pattern.DOTALL);
    private static final Pattern PAIR = Pattern.compile("\\s*\"([A-Za-z]+)\"\\s*:\\s*\"([A-Za-z0-9._\\-]*)\"\\s*(,|$)");

    private ManualState() {}

    /** 解析为键值表；空状态为空表。 */
    static Map<String, String> parse(AdapterState state) {
        Map<String, String> out = new LinkedHashMap<>();
        if (state == null || state.isEmpty()) {
            return out;
        }
        Matcher obj = OBJECT.matcher(state.json());
        if (!obj.matches()) {
            throw invalid();
        }
        String body = obj.group(1).trim();
        Matcher m = PAIR.matcher(body);
        int at = 0;
        while (at < body.length()) {
            if (!m.find(at) || m.start() != at) {
                throw invalid();
            }
            out.put(m.group(1), m.group(2));
            at = m.end();
        }
        return out;
    }

    static AdapterState waiting() {
        return AdapterState.of("{\"" + STAGE + "\":\"" + WAITING_OPERATOR + "\"}");
    }

    private static SpiException invalid() {
        return SpiException.invalidRequest(
                SupplyReasons.ADAPTER_STATE_INVALID, "manual: adapter state is not a flat string map");
    }
}
