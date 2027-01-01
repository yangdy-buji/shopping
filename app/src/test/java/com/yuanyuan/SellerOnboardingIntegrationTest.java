package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.channel.messaging.api.OutboundMessage;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** 商家入驻走真实 HTTP（iteration-5 #1065）：邀请、验证码登录、填资料、审核、员工管理，以及停用、暂停立即生效和商家之间的隔离。 */
class SellerOnboardingIntegrationTest extends SellerHttpTestBase {

    @Test
    void sellerIsInvitedSubmitsGetsReviewedAndOpensTheShop() throws Exception {
        String email = email("owner");
        String id = invite("Acme Goods", email);
        OutboundMessage invite = mail.last(email, "Acme Goods");
        assertThat(invite.textBody()).contains("https://seller.example.test");

        Browser owner = login(email.toUpperCase());
        JsonNode session = ok(owner.get(SELLER + "/auth/session"));
        assertThat(session.get("sellerId").asString()).isEqualTo(id);
        assertThat(session.get("sellerStatus").asString()).isEqualTo("ONBOARDING");
        // 审核通过前只能填资料
        assertThat(session.get("permissions").toString()).isEqualTo("[\"seller:profile\"]");
        error(owner.get(SELLER + "/staff"), 403, "COMMON_FORBIDDEN");
        assertThat(ok(owner.get(SELLER + "/onboarding")).get("application").isNull())
                .isTrue();

        Map<String, Object> profile = profile(owner, "Acme Shop");
        JsonNode bad = error(
                owner.send("POST", SELLER + "/onboarding", with(profile, "registrationNo", "nope")),
                400,
                "MERCHANT_APPLICATION_INVALID");
        assertThat(bad.at("/details/field").asString()).isEqualTo("registrationNo");
        JsonNode submitted = ok(owner.send("POST", SELLER + "/onboarding", profile));
        assertThat(submitted.at("/profile/payout/accountNo").asString()).isEqualTo("****6789");
        error(owner.send("POST", SELLER + "/onboarding", profile), 409, "MERCHANT_APPLICATION_PENDING");

        // 库里没有收款账号与电话的明文
        byte[] stored = jdbc.sql("SELECT profile_enc FROM seller_application WHERE seller_id = :s")
                .param("s", id)
                .query(byte[].class)
                .single();
        assertThat(new String(stored, java.nio.charset.StandardCharsets.ISO_8859_1))
                .doesNotContain("123456789", "415");

        // 退回要写原因，商家看得到
        String first = submitted.get("applicationId").asString();
        assertThat(ok(admin.get(ADMIN + "?pendingOnly=true")).toString()).contains(id);
        error(review(first, false, ""), 400, "COMMON_INVALID_ARGUMENT");
        ok(review(first, false, "Please upload a clearer license"));
        // 审核结果邮件在后台发（#1080）
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(
                        () -> assertThat(mail.last(email, "Changes requested").textBody())
                                .contains("clearer license"));
        assertThat(ok(owner.get(SELLER + "/onboarding"))
                        .at("/application/reviewNote")
                        .asString())
                .contains("clearer license");

        // 账号原样（打码）交回来表示不改
        Map<String, Object> again = with(
                profile,
                "payout",
                Map.of(
                        "accountHolder",
                        "Acme LLC",
                        "bankName",
                        "Test Bank",
                        "bankCode",
                        "110000000",
                        "accountNo",
                        "****6789"));
        String second = ok(owner.send("POST", SELLER + "/onboarding", again))
                .get("applicationId")
                .asString();
        assertThat(ok(admin.send("POST", ADMIN + "/applications/" + second + "/payout", Map.of()))
                        .get("accountNo")
                        .asString())
                .isEqualTo("123456789");
        JsonNode approved = ok(review(second, true, null));
        assertThat(approved.at("/seller/status").asString()).isEqualTo("ACTIVE");
        assertThat(approved.at("/seller/name").asString()).isEqualTo("Acme Shop");
        error(review(second, true, null), 409, "MERCHANT_APPLICATION_REVIEWED");
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM shop WHERE id = :s AND seller_id = :s AND name = 'Acme Shop' AND status = 'OPEN'")
                        .param("s", id)
                        .query(Integer.class)
                        .single())
                .isEqualTo(1);
        // 不用重新登录，权限立即放开
        assertThat(ok(owner.get(SELLER + "/auth/session")).get("permissions").toString())
                .contains("seller:product", "seller:settlement");

        // 改资料再审一次，店铺跟着改，不会多开一家店
        String change = ok(owner.send("POST", SELLER + "/onboarding", with(again, "shopName", "Acme Two")))
                .get("applicationId")
                .asString();
        ok(review(change, true, null));
        assertThat(jdbc.sql("SELECT name FROM shop WHERE seller_id = :s")
                        .param("s", id)
                        .query(String.class)
                        .list())
                .containsExactly("Acme Two");
        assertThat(ok(admin.send("POST", ADMIN + "/" + id + "/payout", Map.of()))
                        .get("accountNo")
                        .asString())
                .isEqualTo("123456789");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = 'merchant:payout:reveal'")
                        .query(Integer.class)
                        .single())
                .isGreaterThanOrEqualTo(2);
    }

    @Test
    void staffChangesAndSuspensionTakeEffectOnTheNextRequest() throws Exception {
        String ownerEmail = email("boss");
        String id = activeSeller("Beta", ownerEmail);
        Browser owner = login(ownerEmail);
        String clerkEmail = email("clerk");
        JsonNode clerk = ok(
                owner.send("POST", SELLER + "/staff", Map.of("email", clerkEmail, "name", "Clerk", "role", "PRODUCT")));
        error(
                owner.send("POST", SELLER + "/staff", Map.of("email", clerkEmail, "name", "Dup", "role", "SERVICE")),
                409,
                "MERCHANT_EMAIL_TAKEN");
        Browser clerkBrowser = login(clerkEmail);
        assertThat(permissions(clerkBrowser)).isEqualTo("[\"seller:product\"]");
        error(clerkBrowser.get(SELLER + "/staff"), 403, "COMMON_FORBIDDEN");
        error(clerkBrowser.get(SELLER + "/onboarding"), 403, "COMMON_FORBIDDEN");

        String clerkPath = SELLER + "/staff/" + clerk.get("staffId").asString();
        JsonNode moved = ok(owner.send("PUT", clerkPath, staff("Clerk", "WAREHOUSE", true, 0)));
        assertThat(permissions(clerkBrowser)).isEqualTo("[\"seller:order:read\",\"seller:order:ship\"]");
        error(owner.send("PUT", clerkPath, staff("Clerk", "WAREHOUSE", true, 0)), 409, "COMMON_CONFLICT");

        // 停用：旧会话失效，恢复后也不能复活，验证码也登不进来
        int version = moved.get("version").asInt();
        ok(owner.send("PUT", clerkPath, staff("Clerk", "WAREHOUSE", false, version)));
        error(clerkBrowser.get(SELLER + "/auth/session"), 401, "COMMON_UNAUTHENTICATED");
        noCodeMailed(clerkEmail);
        ok(owner.send("PUT", clerkPath, staff("Clerk", "WAREHOUSE", true, version + 1)));
        error(clerkBrowser.get(SELLER + "/auth/session"), 401, "COMMON_UNAUTHENTICATED");

        String self = ok(owner.get(SELLER + "/auth/session")).get("staffId").asString();
        error(
                owner.send("PUT", SELLER + "/staff/" + self, staff("Boss", "OWNER", false, 0)),
                409,
                "MERCHANT_STAFF_SELF");

        // 暂停：不能动商品，仍能处理订单与结算；只有未通过审核的才能关闭
        error(status(id, "CLOSED"), 409, "MERCHANT_SELLER_STATE");
        ok(status(id, "SUSPENDED"));
        assertThat(permissions(owner))
                .doesNotContain("seller:product")
                .contains("seller:order:ship", "seller:settlement");
        ok(status(id, "ACTIVE"));
        assertThat(permissions(owner)).contains("seller:product");
    }

    @Test
    void sellersCannotReachEachOtherOrTheOtherAreas() throws Exception {
        String aEmail = email("a");
        String bEmail = email("b");
        String a = activeSeller("Seller A", aEmail);
        activeSeller("Seller B", bEmail);
        Browser ownerA = login(aEmail);
        Browser ownerB = login(bEmail);
        String staffA = ok(ownerA.get(SELLER + "/auth/session")).get("staffId").asString();
        error(
                ownerB.send("PUT", SELLER + "/staff/" + staffA, staff("x", "SERVICE", true, 0)),
                404,
                "MERCHANT_STAFF_NOT_FOUND");
        String keyA = ok(ownerA.get(SELLER + "/onboarding"))
                .at("/application/profile/documents/0/key")
                .asString();
        assertThat(keyA).startsWith("seller-docs/" + a + "/");
        error(ownerB.get(SELLER + "/onboarding/documents?key=" + keyA), 404, "COMMON_NOT_FOUND");
        Map<String, Object> stolen = with(
                profile(ownerB, "Seller B"),
                "documents",
                List.of(Map.of("type", "BUSINESS_LICENSE", "key", keyA, "fileName", "a.pdf")));
        error(ownerB.send("POST", SELLER + "/onboarding", stolen), 400, "MERCHANT_APPLICATION_INVALID");
        // 签名地址能打开，去掉签名打不开
        String url = ok(ownerA.get(SELLER + "/onboarding/documents?key=" + keyA))
                .get("url")
                .asString();
        assertThat(ownerA.fetch(url)).isEqualTo(200);
        assertThat(ownerA.fetch(url.substring(0, url.indexOf('?')))).isEqualTo(403);

        // 三个区域的会话互不相通
        error(ownerA.get(ADMIN), 401, "COMMON_UNAUTHENTICATED");
        error(admin.get(SELLER + "/staff"), 401, "COMMON_UNAUTHENTICATED");
        error(new Browser().get(SELLER + "/auth/session"), 401, "COMMON_UNAUTHENTICATED");
    }

    @Test
    void cancelledInvitationFreesTheEmailAndUnknownEmailsLookTheSame() throws Exception {
        String email = email("cancel");
        String id = invite("Gone", email);
        error(admin.send("POST", ADMIN, inviteBody("Again", email)), 409, "MERCHANT_EMAIL_TAKEN");
        ok(status(id, "CLOSED"));
        String again = invite("Again", email);
        assertThat(again).isNotEqualTo(id);
        // 没登记的邮箱应答一样，但不发邮件：接口开放到公网后不能被拿来给任意邮箱发信
        noCodeMailed(email("nobody"));
        // 自营商家不在这里管理
        error(admin.get(ADMIN + "/1"), 404, "COMMON_NOT_FOUND");
        error(
                admin.send(
                        "POST",
                        ADMIN,
                        Map.of(
                                "sellerName",
                                "x",
                                "cooperationMode",
                                "SELF",
                                "ownerEmail",
                                email("self"),
                                "ownerName",
                                "x")),
                400,
                "COMMON_INVALID_ARGUMENT");
    }
}
