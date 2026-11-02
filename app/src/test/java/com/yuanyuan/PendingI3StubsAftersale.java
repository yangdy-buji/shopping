package com.yuanyuan;

import com.yuanyuan.cs.api.CsCaseInternalApi;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 迭代 3 切片 3（售后）依赖但尚未实现的接口的测试替身（合并时由协调人删除）：{@link CsCaseInternalApi}（实现属切片 5）返回确定的工单号并记录调用。
 * 交易 TradeInternalApi 与履约已由切片 4、切片 1 实现；营销（切片 2）的退赠判定由售后自己的集成测试以 @Primary 替身包装，这里不全局替换。
 */
@Configuration(proxyBeanMethods = false)
public class PendingI3StubsAftersale {

    @Bean
    @ConditionalOnMissingBean(CsCaseInternalApi.class)
    RecordingCsCases pendingCsCaseInternalApi() {
        return new RecordingCsCases();
    }

    /** 记录调用的客服工单替身。 */
    public static class RecordingCsCases implements CsCaseInternalApi {
        public final List<OpenSystemCaseCommand> opened = new CopyOnWriteArrayList<>();

        @Override
        public String openSystemCase(OpenSystemCaseCommand cmd) {
            opened.add(cmd);
            return "CS" + Math.abs((cmd.sourceType() + cmd.sourceNo()).hashCode());
        }
    }
}
