package com.yuanyuan.spi.payment;

import java.util.List;

/**
 * 商家收款账户的状态（契约 1.4，#1068）。
 *
 * @param requirements 渠道还要商家补的资料（渠道的字段名，不含资料内容）
 */
public record PayoutAccount(String channelAccountId, Status status, List<String> requirements) {

    public PayoutAccount {
        requirements = requirements == null ? List.of() : List.copyOf(requirements);
    }

    public enum Status {
        /** 资料没交齐，要商家去渠道开户页继续。 */
        ONBOARDING,
        /** 资料已交，渠道审核中。 */
        REVIEWING,
        /** 可以收款。 */
        ACTIVE,
        /** 渠道停用或不支持。 */
        DISABLED
    }
}
