package fixture.arch.notification;

import com.anthropic.fixture.SdkClientStandIn;
import com.yuanyuan.spi.ai.AiModelProvider;

/** 违规夹具（平台 SPI 计划 N1）：业务模块直接用 Claude SDK、绕过 agent 网关直接拿 AI 契约。 */
public class DirectAiCaller {

    public String draft(AiModelProvider provider, SdkClientStandIn sdk) {
        return provider.descriptor().code() + sdk.send("x");
    }
}
