package com.yuanyuan.agent.application;

import com.yuanyuan.agent.api.AiCompletionApi;

/** 集成测试用：web 角色的测试上下文里没有 worker 的轮询任务，直接推进一轮批量轮询。 */
public final class AgentTestAccess {

    private AgentTestAccess() {}

    public static int pollDueBatches(AiCompletionApi api) {
        return ((AiModelGateway) api).pollDue(AiBatchPollJob.BATCH_LIMIT);
    }
}
