package com.yuanyuan.notification.api;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 弃购邮件的购物车只读来源（通知与统计 §2.1“调用交易模块只读接口”；依赖倒置，同 {@link RecipientResolver}）：通知调用交易会与
 * trade → user → notification 成环，所以接口放在 notification.api，由交易模块实现。只有登录购物车，游客购物车不出现。
 */
public interface AbandonedCartSource {

    /** 购物车最近更新时间落在 [from, to) 的买家，按 userId 升序分页（afterUserId 之后）。 */
    List<Candidate> candidates(Instant from, Instant to, long afterUserId, int limit);

    /**
     * 发送前复核：购物车仍是该次更新（lastUpdatedAt 未变）、此后无新订单、至少一行仍可购买。不满足返回空。
     *
     * @return 最多 maxItems 个仍可购买的商品标题
     */
    Optional<Digest> digest(long userId, Instant lastUpdatedAt, int maxItems);

    record Candidate(long userId, Instant lastUpdatedAt) {}

    /** @param moreCount 未列出的可购买行数 */
    record Digest(List<String> titles, int moreCount) {}
}
