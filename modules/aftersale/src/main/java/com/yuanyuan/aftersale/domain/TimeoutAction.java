package com.yuanyuan.aftersale.domain;

import java.util.Arrays;
import java.util.Optional;

/**
 * 节点超时动作（aftersale_timeout_config.timeout_action，库里存枚举名；设计“超时自动处理”）。
 * 告警与转客服不迁移状态，只清空节点截止时间，避免每轮重复处理。
 */
public enum TimeoutAction {
    /** 待审核超时自动同意（仅 WAIT_SELLER_AUDIT，其他节点转客服）。 */
    AUTO_APPROVE,
    /** 超时关闭（如被拒后买家未重提）。 */
    CLOSE,
    /** 到仓 3 个工作日未验收：按“残次入库待复核”通过并退款（有风控标记转客服）。 */
    AUTO_INSPECT_PASS,
    /** 转客服待办（拦截无回执、退货在途超时等）。 */
    TRANSFER_TO_CS,
    /** 告警并升级客服组长，不自动处理。 */
    ALERT;

    public static Optional<TimeoutAction> parse(String value) {
        return value == null
                ? Optional.empty()
                : Arrays.stream(values()).filter(a -> a.name().equals(value)).findFirst();
    }
}
