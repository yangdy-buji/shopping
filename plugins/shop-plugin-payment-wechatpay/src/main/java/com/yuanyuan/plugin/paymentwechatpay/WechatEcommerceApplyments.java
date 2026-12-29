package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.ApplymentRequest;
import com.yuanyuan.spi.payment.ApplymentStatus;
import com.yuanyuan.spi.payment.ApplymentStatus.State;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.SellerApplymentPort;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** 平台收付通二级商户进件：图片上传、提交、查询。姓名、证件号、银行账号、手机号用微信支付公钥加密后才发出，不进日志。 */
final class WechatEcommerceApplyments implements SellerApplymentPort {

    private static final String PATH = "/v3/ecommerce/applyments/";
    private static final String UPLOAD = "/v3/merchant/media/upload";

    private final WechatPayClient client;

    WechatEcommerceApplyments(WechatPayClient client) {
        this.client = client;
    }

    @Override
    public String uploadImage(CallContext ctx, String fileName, byte[] content) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        boolean png = lower.endsWith(".png");
        if (!png && !lower.endsWith(".jpg") && !lower.endsWith(".bmp")) {
            throw SpiException.invalidRequest(PaymentReasons.STATE, "wechatpay accepts jpg / bmp / png only");
        }
        // 文件名不用商家原来的（可能带姓名）
        String safe = "image" + lower.substring(lower.lastIndexOf('.'));
        ObjectNode meta = WechatPayPaymentProvider.JSON.createObjectNode();
        meta.put("filename", safe);
        meta.put("sha256", WechatPayCrypto.sha256Hex(content));
        String metaJson = WechatPayPaymentProvider.JSON.writeValueAsString(meta);
        String boundary = "----shop" + WechatPayCrypto.nonce();
        ByteArrayOutputStream out = new ByteArrayOutputStream(content.length + 512);
        out.writeBytes(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"meta\";\r\n"
                        + "Content-Type: application/json\r\n\r\n" + metaJson + "\r\n--" + boundary
                        + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + safe
                        + "\";\r\nContent-Type: image/" + (png ? "png" : "jpg") + "\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        out.writeBytes(content);
        out.writeBytes(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        WechatPayClient.Reply r =
                client.upload(ctx, UPLOAD, metaJson, "multipart/form-data; boundary=" + boundary, out.toByteArray());
        if (r.status() / 100 != 2) {
            throw WechatPayClient.classify("media-upload", r, false);
        }
        return WechatPayPaymentProvider.JSON.readTree(r.body()).path("media_id").asString("");
    }

    @Override
    public ApplymentStatus submit(CallContext ctx, ApplymentRequest a) {
        PublicKey key = WechatPayCrypto.publicKey(ctx.credentials().require("wechatpayPublicKey"));
        ObjectNode b = WechatPayPaymentProvider.JSON.createObjectNode();
        b.put("out_request_no", WechatPayMapping.outNo(a.applymentNo(), "out_request_no"));
        b.put("organization_type", a.company() ? "2" : "4");
        ObjectNode license = b.putObject("business_license_info");
        license.put("business_license_copy", a.license().image());
        license.put("business_license_number", a.license().number());
        license.put("merchant_name", a.license().name());
        license.put("legal_person", a.legalPerson().name());
        license.put("company_address", a.license().address());
        license.put(
                "business_time",
                WechatPayPaymentProvider.JSON.writeValueAsString(
                        List.of(a.license().validFrom(), a.license().validTo())));
        ObjectNode id = b.putObject("id_card_info");
        id.put("id_card_copy", a.legalPerson().frontImage());
        id.put("id_card_national", a.legalPerson().backImage());
        id.put("id_card_name", WechatPayCrypto.encryptField(key, a.legalPerson().name()));
        id.put(
                "id_card_number",
                WechatPayCrypto.encryptField(key, a.legalPerson().idNumber()));
        id.put("id_card_valid_time_begin", a.legalPerson().validFrom());
        id.put("id_card_valid_time", a.legalPerson().validTo());
        ObjectNode bank = b.putObject("account_info");
        bank.put("bank_account_type", a.bankAccount().corporate() ? "74" : "75");
        bank.put("account_bank", a.bankAccount().bank());
        bank.put(
                "account_name",
                WechatPayCrypto.encryptField(key, a.bankAccount().accountName()));
        bank.put("bank_name", a.bankAccount().branch());
        bank.put(
                "account_number",
                WechatPayCrypto.encryptField(key, a.bankAccount().accountNumber()));
        // 联系人只支持法定代表人或经营者本人：用经办人要另交授权函
        ObjectNode contact = b.putObject("contact_info");
        contact.put("contact_type", "65");
        contact.put(
                "contact_name",
                WechatPayCrypto.encryptField(key, a.legalPerson().name()));
        contact.put("mobile_phone", WechatPayCrypto.encryptField(key, a.contactPhone()));
        ObjectNode scene = b.putObject("sales_scene_info");
        scene.put("store_name", a.storeName());
        scene.put("store_url", a.storeUrl());
        b.put("merchant_shortname", a.shortName());
        WechatPayClient.Reply r =
                client.call(ctx, "POST", PATH, WechatPayPaymentProvider.JSON.writeValueAsString(b), false);
        // 同一申请已在审核：当作已提交
        if (r.status() / 100 != 2 && !"RESOURCE_ALREADY_EXISTS".equals(WechatPayClient.errorCode(r))) {
            throw WechatPayClient.classify("applyment", r, false);
        }
        return new ApplymentStatus(State.REVIEWING, null, null, List.of());
    }

    @Override
    public ApplymentStatus query(CallContext ctx, String applymentNo) {
        JsonNode r = client.json(
                ctx,
                "applyment-query",
                "GET",
                PATH + "out-request-no/" + WechatPayMapping.outNo(applymentNo, "out_request_no"),
                null,
                false);
        State state = switch (r.path("applyment_state").asString("")) {
            case "ACCOUNT_NEED_VERIFY" -> State.NEED_VERIFY;
            case "NEED_SIGN" -> State.NEED_SIGN;
            case "REJECTED" -> State.REJECTED;
            case "FINISH" -> State.ACTIVE;
            case "FROZEN", "CANCELED" -> State.DISABLED;
            default -> State.REVIEWING;
        };
        String url = switch (state) {
            case NEED_VERIFY -> r.path("legal_validation_url").asString(null);
            case NEED_SIGN -> r.path("sign_url").asString(null);
            default -> null;
        };
        // 二级商户号在待签约时就会返回，但签约完成前不能收款
        String account = state == State.ACTIVE ? r.path("sub_mchid").asString(null) : null;
        return new ApplymentStatus(state, account, url, notes(r));
    }

    private static List<String> notes(JsonNode r) {
        List<String> out = new ArrayList<>();
        for (JsonNode d : r.path("audit_detail")) {
            out.add(d.path("param_name").asString("") + "："
                    + d.path("reject_reason").asString(""));
        }
        JsonNode v = r.path("account_validation");
        if (v.path("pay_amount").asLong() > 0) {
            out.add("请用提交的结算账户打款 "
                    + BigDecimal.valueOf(v.path("pay_amount").asLong(), 2).toPlainString() + " 元到："
                    + v.path("destination_account_name").asString("") + "，"
                    + v.path("destination_account_bank").asString("") + "，账号 "
                    + v.path("destination_account_number").asString("") + "，备注 "
                    + v.path("remark").asString("") + "，截止 "
                    + v.path("deadline").asString(""));
        }
        return out;
    }
}
