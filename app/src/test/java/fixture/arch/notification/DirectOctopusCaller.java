package fixture.arch.notification;

import com.yuanyuan.mw.llm.completion.CompletionPort;
import fixture.arch.channel.ai.OctopusClientOk;

/** 违规夹具（变更 ao-#1）：业务模块绕过 agent 网关直接调 Octopus 的 RPC，或直接用 channel-ai。 */
public class DirectOctopusCaller {

    public boolean available(CompletionPort port, OctopusClientOk client) {
        return port != null && client != null;
    }
}
