package com.yuanyuan.b2b.api;

import com.yuanyuan.user.api.RiskApi.RiskScene;

/** 买家接口的防刷：人机验证（Turnstile，经风控）与频率 / 黑名单。都不要在数据库事务里调用。 */
public interface B2bGuardApi {

    /**
     * 人机验证没启用则放行；启用时令牌为空、无效、渠道不可用一律 B2B_HUMAN_CHECK_FAILED（失败即拒）。令牌一次性，同一请求里只验一次。
     */
    void requireHuman(String turnstileToken, String ip);

    /** 人机验证的公开站点 key；没启用为 null。 */
    String siteKey();

    /**
     * 频率与黑名单判定，每次提交调用一次（会计数）。BLOCK → B2B_SUBMIT_BLOCKED；超限而人机验证没启用 → COMMON_RATE_LIMITED（没有办法证明是真人，不放行）。
     *
     * @return CHALLENGE 表示必须另带一个通过的 Turnstile 令牌：调用方接着调 {@link #requireHuman}（平时免验证的入口也要）
     */
    Verdict assess(RiskScene scene, String email, String ip);

    enum Verdict {
        ALLOW,
        CHALLENGE
    }
}
