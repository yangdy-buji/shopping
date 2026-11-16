package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.user.api.PassportApi.Collision;
import com.yuanyuan.user.api.PassportApi.Decision;
import com.yuanyuan.user.api.PassportApi.ImportReport;
import com.yuanyuan.user.api.PassportApi.PassportMember;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 令牌缓存时长与 Passport 迁移导入报告的线上形状（字段名照 Passport rbac/ImportDtos）。 */
class PassportServiceClientTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void tokenCacheDurationHandlesMissingAndShortExpiry() {
        assertThat(PassportServiceClient.cacheFor(300)).isEqualTo(Duration.ofSeconds(240));
        assertThat(PassportServiceClient.cacheFor(120)).isEqualTo(Duration.ofSeconds(60));
        assertThat(PassportServiceClient.cacheFor(119)).isEqualTo(Duration.ofSeconds(59));
        assertThat(PassportServiceClient.cacheFor(30)).isEqualTo(Duration.ofSeconds(15));
        assertThat(PassportServiceClient.cacheFor(0)).isZero();
        assertThat(PassportServiceClient.cacheFor(-5)).isZero();
    }

    /** Passport 409 import_undecided 的响应体：error、message 与报告字段并列。 */
    @Test
    void importReportRoundTripsPassportJson() {
        String body = """
                {"error":"import_undecided","message":"import_undecided",
                 "wouldCreate":[{"externalId":"12","email":"a@x.test","username":"a@x.test"}],
                 "wouldLink":[{"externalId":"13","email":"b@x.test","username":"bob"}],
                 "wouldUpdate":[{"externalId":"14","email":"c@x.test","username":"carol"}],
                 "skipped":["d@x.test"],
                 "collisions":[{"email":"b@x.test","existingUsername":"bob","existingAdmin":true,"decision":"link"},
                               {"email":"e@x.test","existingUsername":"eve","existingAdmin":false,"decision":null}],
                 "invalid":[{"email":"f@x.test","reason":"bad_password_hash"},{"email":"g@x.test","reason":"unknown_role"}],
                 "undecided":["e@x.test"],
                 "presetDiffs":[{"key":"cs","onlyInProduction":["cs:settings"],"onlyInCode":[]}],
                 "roleMapping":[{"localId":4,"roleKey":"cs","preset":true},{"localId":40,"roleKey":"role_40","preset":false}],
                 "result":[{"externalId":"12","sub":"s-12","action":"created"},{"externalId":"15","sub":null,"action":"skipped"}],
                 "needsActivation":[{"externalId":"12","email":"a@x.test","sub":null}],
                 "presetProblems":[{"localId":99,"key":"nope","reason":"unknown_preset_role"}]}
                """;
        ImportReport r = json.readValue(body, ImportReport.class);
        assertThat(r.wouldCreate())
                .singleElement()
                .satisfies(a -> assertThat(a.externalId()).isEqualTo("12"));
        assertThat(r.wouldLink()).extracting(a -> a.username()).containsExactly("bob");
        assertThat(r.wouldUpdate()).extracting(a -> a.username()).containsExactly("carol");
        assertThat(r.skipped()).containsExactly("d@x.test");
        assertThat(r.collisions())
                .containsExactly(
                        new Collision("b@x.test", "bob", true, "link"), new Collision("e@x.test", "eve", false, null));
        assertThat(r.invalid()).extracting(i -> i.reason()).containsExactly("bad_password_hash", "unknown_role");
        assertThat(r.undecided()).containsExactly("e@x.test");
        assertThat(r.presetDiffs()).singleElement().satisfies(d -> {
            assertThat(d.key()).isEqualTo("cs");
            assertThat(d.onlyInProduction()).containsExactly("cs:settings");
        });
        assertThat(r.roleMapping()).extracting(m -> m.preset()).containsExactly(true, false);
        assertThat(r.result()).extracting(x -> x.action()).containsExactly("created", "skipped");
        assertThat(r.needsActivation())
                .singleElement()
                .satisfies(a -> assertThat(a.sub()).isNull());
        assertThat(r.presetProblems()).singleElement().satisfies(p -> {
            assertThat(p.localId()).isEqualTo(99L);
            assertThat(p.key()).isEqualTo("nope");
            assertThat(p.reason()).isEqualTo("unknown_preset_role");
        });
        // 重新序列化再读回不丢字段
        assertThat(json.readValue(json.writeValueAsString(r), ImportReport.class))
                .isEqualTo(r);
    }

    @Test
    void toStringNeverPrintsPlainEmail() {
        PassportMember m = new PassportMember(
                "s-1", "alice", "alice@example.test", "Alice", true, "ACTIVE", "12", List.of("cs"), Instant.EPOCH);
        assertThat(m.toString()).doesNotContain("alice@example.test").contains("a***@example.test");
        assertThat(new Decision("bob@example.test", "link", "bob").toString()).doesNotContain("bob@example.test");
        assertThat(new Collision("bob@example.test", "bob", true, null).toString())
                .doesNotContain("bob@example.test");
        assertThat(new PassportMember(null, null, null, null, false, null, null, List.of(), null).toString())
                .contains("email=null");
    }
}
