package com.yuanyuan.plugin.publishzernio;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.publish.AccountLinkPort;
import com.yuanyuan.spi.publish.AspectRatio;
import com.yuanyuan.spi.publish.MediaItem;
import com.yuanyuan.spi.publish.Platform;
import com.yuanyuan.spi.publish.PostMetrics;
import com.yuanyuan.spi.publish.PublishOutcome;
import com.yuanyuan.spi.publish.PublishRequest;
import com.yuanyuan.spi.tck.publish.PublisherProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.trend.CountingBudget;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 请求形态（Idempotency-Key 头、账号 id、Pinterest 链接）、指标换算、账号列表与连接链接。 */
class ZernioPublisherTest {

    final TaxStubServer server = new TaxStubServer();
    final ZernioStub stub = new ZernioStub();
    final ZernioPublisher p = new ZernioPublisher();

    @AfterEach
    void stop() {
        server.close();
    }

    CallContext ctx() {
        server.respondWith(stub::respond);
        return PublisherProviderTck.callContext(
                Map.of("apiKey", ZernioPublisherTckTest.KEY),
                Map.of("base-url", server.baseUrl() + "/api/v1", "profile-id", "prof1"),
                CountingBudget.allowing());
    }

    @Test
    void postCarriesIdempotencyHeaderAccountAndLink() {
        PublishOutcome o = p.publish(
                ctx(),
                new PublishRequest(
                        "555",
                        Platform.PINTEREST,
                        ZernioStub.ACCOUNT,
                        "Neck fan",
                        List.of(MediaItem.image("https://static.example.com/assets/a.png", AspectRatio.PORTRAIT_2_3)),
                        "https://www.example.com/p/fan-1?utm_source=pinterest",
                        "Neck fan",
                        null,
                        false));
        assertThat(o).isInstanceOf(PublishOutcome.Published.class);
        TaxStubServer.Request post = server.requests().getFirst();
        assertThat(post.header("idempotency-key")).isEqualTo("555");
        assertThat(post.body())
                .contains("\"accountId\":\"" + ZernioStub.ACCOUNT + "\"")
                .contains("\"publishNow\":true")
                .contains("\"link\":\"https://www.example.com/p/fan-1?utm_source=pinterest\"")
                .contains("\"type\":\"image\"");
        PostMetrics m = p.metrics()
                .orElseThrow()
                .metrics(ctx(), ((PublishOutcome.Published) o).ref())
                .orElseThrow();
        assertThat(m.impressions()).isEqualTo(800);
        assertThat(m.engagements()).isEqualTo(43);
        assertThat(m.clicks()).isEqualTo(21);
    }

    @Test
    void accountsAndConnectLink() {
        CallContext c = ctx();
        List<AccountLinkPort.LinkedAccount> a = p.accountLink().orElseThrow().linkedAccounts(c);
        assertThat(a).singleElement().satisfies(x -> {
            assertThat(x.platform()).isEqualTo(Platform.PINTEREST);
            assertThat(x.accountRef()).isEqualTo(ZernioStub.ACCOUNT);
            assertThat(x.handle()).isEqualTo("vsmallshop");
        });
        String url = p.accountLink()
                .orElseThrow()
                .connectLink(
                        c,
                        new AccountLinkPort.ConnectRequest(Platform.PINTEREST, "https://admin.example.com/a?s=1", "s"))
                .url();
        assertThat(url).startsWith("https://zernio.example.com/oauth/pinterest");
        String q = server.requests().getLast().path();
        assertThat(q).contains("profileId=prof1").contains("redirect_url=https%3A%2F%2Fadmin.example.com");
    }
}
