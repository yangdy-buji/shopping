package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.b2b.domain.SiteStorage;
import com.yuanyuan.b2b.infrastructure.SiteBuildInfoClient;
import com.yuanyuan.channel.open.api.SiteDeployApi;
import org.junit.jupiter.api.Test;

/** 开关、站点桶、构建钩子、站点地址缺一不可。 */
class PublishAvailabilityTest {

    @Test
    void everythingIsRequired() {
        for (int off = 0; off < 16; off++) {
            B2bSettings settings = mock(B2bSettings.class);
            SiteStorage storage = mock(SiteStorage.class);
            SiteDeployApi deploy = mock(SiteDeployApi.class);
            SiteBuildInfoClient site = mock(SiteBuildInfoClient.class);
            when(settings.publishEnabled()).thenReturn((off & 1) == 0);
            when(storage.available()).thenReturn((off & 2) == 0);
            when(deploy.configured("voyageseek")).thenReturn((off & 4) == 0);
            when(site.configured()).thenReturn((off & 8) == 0);
            PublishAvailability a = new PublishAvailability(settings, storage, deploy, site);
            assertThat(a.available()).as("off=" + off).isEqualTo(off == 0);
            assertThat(a.configured()).isEqualTo(off < 2);
        }
    }
}
