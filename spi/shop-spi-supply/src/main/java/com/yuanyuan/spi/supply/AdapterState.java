package com.yuanyuan.spi.supply;

import com.yuanyuan.spi.SpiException;
import java.nio.charset.StandardCharsets;

/**
 * 包记住「下单协议走到哪一步」的不透明状态：一个 JSON 对象（UTF-8 不超过 {@value #MAX_BYTES} 字节），平台原样落库（JSON 列）、下次调用带回，
 * 不解读其内容。超限或不是 JSON 对象时抛 {@link SpiException}（请求非法，原因码 {@link SupplyReasons#ADAPTER_STATE_TOO_LARGE} /
 * {@link SupplyReasons#ADAPTER_STATE_INVALID}）。不要在里面放买家收件信息与凭证（落库不加密）。
 *
 * @param json JSON 对象文本
 */
public record AdapterState(String json) {

    /** 上限 4 KB。 */
    public static final int MAX_BYTES = 4096;

    /** 第一次提交时的状态。 */
    public static final AdapterState EMPTY = new AdapterState("{}");

    public AdapterState {
        if (json == null) {
            throw SpiException.invalidRequest(SupplyReasons.ADAPTER_STATE_INVALID, "adapter state is required");
        }
        int bytes = json.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > MAX_BYTES) {
            throw SpiException.invalidRequest(
                    SupplyReasons.ADAPTER_STATE_TOO_LARGE, "adapter state is " + bytes + " bytes, limit " + MAX_BYTES);
        }
        if (!JsonSyntax.isObject(json)) {
            throw SpiException.invalidRequest(
                    SupplyReasons.ADAPTER_STATE_INVALID, "adapter state must be a JSON object");
        }
    }

    public static AdapterState of(String json) {
        return new AdapterState(json);
    }

    public boolean isEmpty() {
        return JsonSyntax.isEmptyObject(json);
    }

    /** 状态里可能有供应商订单号等：只输出长度。 */
    @Override
    public String toString() {
        return "AdapterState[" + json.length() + " chars]";
    }
}
