package com.yuanyuan.web.b2b;

/**
 * 人机验证（端口）。真实实现是 b2b.api 的 B2bGuardApi.requireHuman（步 2 T5）；没有实现时由 {@link HumanChecks} 按 Turnstile 是否启用
 * 放行或拒绝，不会静默放行。
 */
interface HumanCheck {

    /** 没通过抛异常；没启用人机验证放行。外部调用，不在数据库事务里。 */
    void require(String token, String ip);
}
