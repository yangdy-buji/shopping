package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.domain.SiteStorage;
import com.yuanyuan.b2b.infrastructure.SiteBuildInfoClient;
import com.yuanyuan.channel.open.api.SiteDeployApi;
import org.springframework.stereotype.Component;

/** 站点发布能不能用：开关打开，且站点桶、构建钩子、站点地址都配好。只看配置，不访问外部。 */
@Component
class PublishAvailability {

    private final B2bSettings settings;
    private final SiteStorage storage;
    private final SiteDeployApi deploy;
    private final SiteBuildInfoClient buildInfo;

    PublishAvailability(
            B2bSettings settings, SiteStorage storage, SiteDeployApi deploy, SiteBuildInfoClient buildInfo) {
        this.settings = settings;
        this.storage = storage;
        this.deploy = deploy;
        this.buildInfo = buildInfo;
    }

    boolean enabled() {
        return settings.publishEnabled();
    }

    boolean configured() {
        return storage.available() && deploy.configured(SiteDeployApi.VOYAGESEEK) && buildInfo.configured();
    }

    boolean available() {
        return enabled() && configured();
    }
}
