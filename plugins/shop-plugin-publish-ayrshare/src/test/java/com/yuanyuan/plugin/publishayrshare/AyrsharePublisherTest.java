package com.yuanyuan.plugin.publishayrshare;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.publish.AccountLinkPort;
import com.yuanyuan.spi.publish.AspectRatio;
import com.yuanyuan.spi.publish.MediaItem;
import com.yuanyuan.spi.publish.Platform;
import com.yuanyuan.spi.publish.PostMetrics;
import com.yuanyuan.spi.publish.PublishOutcome;
import com.yuanyuan.spi.publish.PublishRequest;
import com.yuanyuan.spi.tck.publish.PublisherBehaviorTck.Scenario;
import com.yuanyuan.spi.tck.publish.PublisherProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.trend.CountingBudget;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 请求形态、先查后发、失败后换幂等键后缀、指标换算、账号同步与连接链接。 */
class AyrsharePublisherTest {

    final TaxStubServer server = new TaxStubServer();
    final AyrshareStub stub = new AyrshareStub();
    final AyrsharePublisher p = new AyrsharePublisher();

    @AfterEach
    void stop() {
        server.close();
    }

    CallContext ctx() {
        server.respondWith(stub::respond);
        return PublisherProviderTck.callContext(
                Map.of("apiKey", AyrsharePublisherTckTest.KEY),
                Map.of("base-url", server.baseUrl() + "/api", "timeout-ms", "2000"),
                CountingBudget.allowing());
    }

    static PublishRequest req(String key) {
        return new PublishRequest(
                key,
                Platform.PINTEREST,
                "pinterest",
                "Neck fan #summer",
                List.of(MediaItem.image("https://static.example.com/assets/a.png", AspectRatio.PORTRAIT_2_3)),
                "https://www.example.com/p/fan-1?utm_source=pinterest",
                "Neck fan",
                null,
                false);
    }

    @Test
    void postCarriesNotesKeyPinterestOptionsAndBearer() {
        PublishOutcome o = p.publish(ctx(), req("777"));
        assertThat(o).isInstanceOf(PublishOutcome.Published.class);
        assertThat(((PublishOutcome.Published) o).url()).startsWith("https://www.pinterest.com/pin/");
        TaxStubServer.Request post = server.requests().stream()
                .filter(r -> r.method().equals("POST"))
                .findFirst()
                .orElseThrow();
        assertThat(post.body())
                .contains("\"notes\":\"pv:777\"")
                .contains("\"idempotencyKey\":\"777.0\"")
                .contains("\"pinterestOptions\"")
                .contains("utm_source=pinterest")
                .contains("\"mediaUrls\":[\"https://static.example.com/assets/a.png\"]");
        assertThat(post.header("authorization")).isEqualTo("Bearer " + AyrsharePublisherTckTest.KEY);
        assertThat(server.requests().getFirst().pathOnly()).endsWith("/history");
    }

    @Test
    void failedAttemptsMoveToTheNextKeySuffix() {
        CallContext c = ctx();
        stub.posts.add(new AyrshareStub.Post("old1", "pv:888", "pinterest", "error"));
        p.publish(c, req("888"));
        assertThat(server.requests().stream()
                        .filter(r -> r.method().equals("POST"))
                        .findFirst()
                        .orElseThrow()
                        .body())
                .contains("\"idempotencyKey\":\"888.1\"");
    }

    @Test
    void metricsAreMappedFromPinterestFields() {
        CallContext c = ctx();
        PublishOutcome.Published o = (PublishOutcome.Published) p.publish(c, req("999"));
        PostMetrics m = p.metrics().orElseThrow().metrics(c, o.ref()).orElseThrow();
        assertThat(m.impressions()).isEqualTo(120);
        assertThat(m.clicks()).isEqualTo(7);
        assertThat(m.saves()).isEqualTo(3);
        assertThat(m.engagements()).isEqualTo(3);
    }

    @Test
    void linkedAccountsSkipUnsupportedNetworksAndConnectLinkUsesTheDashboard() {
        CallContext c = ctx();
        stub.scenario = Scenario.OK;
        List<AccountLinkPort.LinkedAccount> a = p.accountLink().orElseThrow().linkedAccounts(c);
        assertThat(a)
                .extracting(AccountLinkPort.LinkedAccount::platform)
                .containsExactly(Platform.PINTEREST, Platform.INSTAGRAM);
        assertThat(a.getFirst().handle()).isEqualTo("vsmallshop");
        assertThat(a.getFirst().accountRef()).isEqualTo("pinterest");
        String url = p.accountLink()
                .orElseThrow()
                .connectLink(
                        c, new AccountLinkPort.ConnectRequest(Platform.INSTAGRAM, "https://admin.example.com/x", null))
                .url();
        assertThat(url).startsWith(AyrsharePublisher.DEFAULT_CONNECT_URL).contains("platform=instagram");
    }
}
