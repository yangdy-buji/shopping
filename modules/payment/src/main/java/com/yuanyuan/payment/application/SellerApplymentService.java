package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ApplymentView;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.SellerApplymentApi;
import com.yuanyuan.payment.infrastructure.SellerApplymentMapper;
import com.yuanyuan.payment.infrastructure.SellerApplymentRow;
import com.yuanyuan.payment.infrastructure.SellerPayoutMapper;
import com.yuanyuan.payment.infrastructure.SellerPayoutRows.AccountRow;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 商家开户申请（iteration-5 #1072）。先落一行占住再提交，结果没确认时停在 SUBMITTING，商家可以再交（同一申请号，渠道不会重复受理）；
 * 定时任务也会向渠道核对。开通时把渠道账户号写进商家收款账户。
 */
@Service
class SellerApplymentService implements SellerApplymentApi {

    private static final Logger log = LoggerFactory.getLogger(SellerApplymentService.class);
    private static final Set<String> SETTLED = Set.of("REJECTED", "ACTIVE", "DISABLED");
    /** 提交要两三次渠道调用；这段时间内不接受第二次提交。 */
    private static final Duration SUBMIT_LEASE = Duration.ofSeconds(30);

    private final SellerApplymentMapper mapper;
    private final SellerPayoutMapper accounts;
    private final ChannelPaymentApi channels;
    private final PaySupport s;
    private final IdGenerator ids;
    private final String provider;

    SellerApplymentService(
            SellerApplymentMapper mapper,
            SellerPayoutMapper accounts,
            ChannelPaymentApi channels,
            PaySupport s,
            IdGenerator ids,
            @Value("${shop.seller.payout-provider:}") String provider) {
        this.mapper = mapper;
        this.accounts = accounts;
        this.channels = channels;
        this.s = s;
        this.ids = ids;
        this.provider = provider;
    }

    @Override
    public boolean available() {
        return !provider.isBlank() && channels.supportsSellerApplyment(provider);
    }

    @Override
    public Optional<SellerApplymentView> applyment(long sellerId) {
        return Optional.ofNullable(mapper.find(sellerId)).map(SellerApplymentService::view);
    }

    @Override
    public Optional<SellerApplymentView> refreshApplyment(long sellerId) {
        SellerApplymentRow r = mapper.find(sellerId);
        if (r != null && !"REJECTED".equals(r.status)) {
            check(r);
        }
        return applyment(sellerId);
    }

    @Override
    public String uploadImage(byte[] content) {
        requireAvailable();
        String ext = imageType(content);
        if (ext == null || content.length > MAX_IMAGE_BYTES) {
            throw invalid("image");
        }
        return channels.uploadApplymentImage(provider, "image." + ext, content);
    }

    @Override
    public SellerApplymentView submitApplyment(long sellerId, long staffId, SellerApplymentForm f) {
        requireAvailable();
        validate(f);
        LocalDateTime now = s.nowUtc();
        SellerApplymentRow r = mapper.find(sellerId);
        boolean first = r == null;
        if (first) {
            r = new SellerApplymentRow();
            r.sellerId = sellerId;
            r.applymentNo = "AP" + ids.nextId();
            r.provider = provider;
            r.version = 0;
        } else if ("SUBMITTING".equals(r.status) && r.submittedAt.isAfter(now.minus(SUBMIT_LEASE))) {
            throw new BizException(PaymentError.PAY_SELLER_APPLYMENT_IN_PROGRESS);
        }
        r.accountTail = f.accountNumber().substring(f.accountNumber().length() - 4);
        r.submittedBy = staffId;
        r.submittedAt = now;
        if ((first ? mapper.insert(r) : mapper.resubmit(r)) == 0) {
            throw new BizException(PaymentError.PAY_SELLER_APPLYMENT_IN_PROGRESS);
        }
        r.version = first ? 0 : r.version + 1;
        try {
            record(r, channels.submitApplyment(command(r, f)));
        } catch (BizException e) {
            log.warn("seller applyment {} not accepted: {}", r.applymentNo, e.code());
            if (ChannelPaymentError.CHANNEL_PAYMENT_STATE.name().equals(e.code())) {
                throw new BizException(PaymentError.PAY_SELLER_APPLYMENT_INVALID);
            }
            throw e;
        }
        return applyment(sellerId).orElseThrow();
    }

    /** 定时任务：核对还没有结果的申请。 */
    void refreshOpen() {
        for (SellerApplymentRow r : mapper.open(s.nowUtc().minusMinutes(9))) {
            check(r);
        }
    }

    private void check(SellerApplymentRow r) {
        try {
            record(r, channels.queryApplyment(r.provider, r.applymentNo));
        } catch (BizException e) {
            // 没提交成功的申请渠道查不到，留着等商家再交；其余是渠道暂时不可用
            log.info("seller applyment {} not checked: {}", r.applymentNo, e.code());
            mapper.checked(r.sellerId, s.nowUtc());
        }
    }

    private void record(SellerApplymentRow r, ApplymentView v) {
        String notes = String.join("\n", v.notes());
        s.tx(st -> {
            LocalDateTime now = s.nowUtc();
            if (mapper.record(
                            r.sellerId,
                            r.version,
                            v.status(),
                            v.actionUrl(),
                            notes.substring(0, Math.min(2000, notes.length())),
                            now)
                    == 0) {
                return null;
            }
            AccountRow a = accounts.account(r.sellerId);
            boolean active = "ACTIVE".equals(v.status());
            if (active && a == null) {
                a = new AccountRow();
                a.sellerId = r.sellerId;
                a.provider = r.provider;
                a.channelAccountId = v.channelAccountId();
                a.requirements = "";
            }
            if (a != null && r.provider.equals(a.provider) && SETTLED.contains(v.status())) {
                a.status = active ? "ACTIVE" : "DISABLED";
                a.checkedAt = now;
                accounts.saveAccount(a);
            }
            return null;
        });
    }

    // ---- 校验 ----

    private void requireAvailable() {
        if (!available()) {
            throw new BizException(PaymentError.PAY_SELLER_PAYOUT_UNAVAILABLE);
        }
    }

    /** 渠道一次只报一个错，能在这里查出来的先查。 */
    private static void validate(SellerApplymentForm f) {
        text(f.shortName(), 64, "shortName");
        text(f.licenseImage(), 256, "licenseImage");
        matches(f.licenseNumber(), "[0-9A-Z]{15}|[0-9A-Z]{18}", "licenseNumber");
        text(f.licenseName(), 128, "licenseName");
        text(f.licenseAddress(), 128, "licenseAddress");
        period(f.licenseFrom(), f.licenseTo(), "licenseTo");
        text(f.personName(), 64, "personName");
        matches(f.idNumber(), "\\d{17}[0-9X]", "idNumber");
        text(f.idFrontImage(), 256, "idFrontImage");
        text(f.idBackImage(), 256, "idBackImage");
        period(f.idFrom(), f.idTo(), "idTo");
        if (f.company() && !f.corporateAccount()) {
            throw invalid("corporateAccount");
        }
        if (f.bank() == null || !BANKS.contains(f.bank())) {
            throw invalid("bank");
        }
        text(f.branch(), 128, "branch");
        text(f.accountName(), 128, "accountName");
        matches(f.accountNumber(), "\\d{8,30}", "accountNumber");
        matches(f.contactPhone(), "1\\d{10}", "contactPhone");
        text(f.storeName(), 256, "storeName");
        text(f.storeUrl(), 1024, "storeUrl");
    }

    private static void text(String v, int max, String field) {
        if (v == null || v.isBlank() || v.length() > max) {
            throw invalid(field);
        }
    }

    private static void matches(String v, String regex, String field) {
        if (v == null || !v.matches(regex)) {
            throw invalid(field);
        }
    }

    private static void period(String from, String to, String field) {
        try {
            LocalDate start = LocalDate.parse(from);
            if (!LONG_TERM.equals(to) && !LocalDate.parse(to).isAfter(start)) {
                throw invalid(field);
            }
        } catch (DateTimeParseException | NullPointerException e) {
            throw invalid(field);
        }
    }

    private static BizException invalid(String field) {
        return new BizException(
                PaymentError.PAY_SELLER_APPLYMENT_INVALID,
                PaymentError.PAY_SELLER_APPLYMENT_INVALID.defaultMessage(),
                Map.of("field", field));
    }

    /** 按文件头判断，不信文件名。 */
    private static String imageType(byte[] b) {
        if (b == null || b.length < 8) {
            return null;
        }
        if ((b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8) {
            return "jpg";
        }
        return (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G' ? "png" : null;
    }

    private static ChannelPaymentApi.ApplymentCommand command(SellerApplymentRow r, SellerApplymentForm f) {
        return new ChannelPaymentApi.ApplymentCommand(
                r.provider,
                r.applymentNo,
                f.company(),
                f.shortName(),
                f.licenseImage(),
                f.licenseNumber(),
                f.licenseName(),
                f.licenseAddress(),
                f.licenseFrom(),
                f.licenseTo(),
                f.personName(),
                f.idNumber(),
                f.idFrontImage(),
                f.idBackImage(),
                f.idFrom(),
                f.idTo(),
                f.corporateAccount(),
                f.bank(),
                f.branch(),
                f.accountName(),
                f.accountNumber(),
                f.contactPhone(),
                f.storeName(),
                f.storeUrl());
    }

    private static SellerApplymentView view(SellerApplymentRow r) {
        return new SellerApplymentView(
                r.applymentNo,
                r.provider,
                r.status,
                r.accountTail,
                r.actionUrl,
                r.notes == null || r.notes.isEmpty() ? List.of() : List.of(r.notes.split("\n")),
                r.submittedAt.toInstant(ZoneOffset.UTC),
                r.checkedAt.toInstant(ZoneOffset.UTC));
    }
}
