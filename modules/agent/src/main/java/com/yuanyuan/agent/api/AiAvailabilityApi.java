package com.yuanyuan.agent.api;

/** AI 现在能不能用（只读，不调用模型；B2B 步 4 b2b-#34）。展示与路由用，真正调用仍以 {@link AiCompletionApi} 的结果为准。 */
public interface AiAvailabilityApi {

    /** 开关 {@code agent.ai} 开着，且总预算与该角色的子预算都没有用完。 */
    boolean available(String role);
}
