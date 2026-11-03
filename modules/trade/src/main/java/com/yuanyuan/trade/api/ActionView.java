package com.yuanyuan.trade.api;

import com.yuanyuan.common.i18n.DefaultMessages;
import com.yuanyuan.common.i18n.MessageText;
import java.time.Instant;
import java.util.List;

/**
 * 可执行操作（订单、售后单、服务券、订阅共用的约定）：由 {@link OrderActionPolicy} 计算，接口层原样透传。
 *
 * <p>提示文案 I18N 第二阶段 · 交易（iteration-4 #290）：不可用原因由 {@code reasonKey} + {@code reasonArgs} 表达，{@code reason}
 * 是构造时从基础资源文件取的英文兜底；执行侧（{@link OrderActionPolicy#check}）按同一 key 抛 TRADE_ACTION_NOT_ALLOWED。
 *
 * @param code 动作编码，见 {@link OrderActionCodes}；挂在服务行上的动作后缀行号，如 BOOK_SERVICE:{itemId}
 * @param reason 不可用原因（面向用户的英文文案）
 * @param deadline 可执行截止时间，如待支付的 pay_deadline
 * @param reasonKey 不可用原因的资源 key；null 表示只有固定文案 reason
 * @param reasonArgs 文案参数（已转字符串，不含个人信息）
 */
public record ActionView(
        String code, boolean enabled, String reason, Instant deadline, String reasonKey, List<String> reasonArgs) {

    public ActionView {
        reasonArgs = reasonArgs == null ? List.of() : List.copyOf(reasonArgs);
    }

    public ActionView(String code, boolean enabled, String reason, Instant deadline) {
        this(code, enabled, reason, deadline, null, List.of());
    }

    /** 不可用，原因按资源 key。 */
    public static ActionView disabled(String code, MessageText reason, Instant deadline) {
        return new ActionView(
                code, false, DefaultMessages.find(reason).orElse(null), deadline, reason.key(), reason.args());
    }

    /** 不可用原因的 key 与参数；没有 key（旧式固定文案或可用）时为 null。 */
    public MessageText reasonText() {
        return reasonKey == null ? null : new MessageText(reasonKey, reasonArgs);
    }
}
