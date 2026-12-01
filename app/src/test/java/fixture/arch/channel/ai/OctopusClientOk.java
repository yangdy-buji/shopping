package fixture.arch.channel.ai;

import com.yuanyuan.mw.llm.completion.CompletionPort;

/** 合规夹具（变更 ao-#1）：AI 渠道里引用 Octopus 的补全契约。 */
public class OctopusClientOk {

    public boolean available(CompletionPort port) {
        return port != null;
    }
}
