package fixture.arch.notification;

import com.yuanyuan.spi.analytics.AnalyticsSinkProvider;

/** 违规夹具（平台 SPI 计划 K2）：业务模块绕过 analytics 的发件箱直接拿分析契约。 */
public class DirectAnalyticsCaller {

    public String sink(AnalyticsSinkProvider provider) {
        return provider.descriptor().code();
    }
}
