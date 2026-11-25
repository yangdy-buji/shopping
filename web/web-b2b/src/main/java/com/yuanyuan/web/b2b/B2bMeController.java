package com.yuanyuan.web.b2b;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.BuyerQuoteApi;
import com.yuanyuan.b2b.api.BuyerQuoteApi.BuyerQuote;
import com.yuanyuan.b2b.api.BuyerQuoteApi.QuotePdf;
import com.yuanyuan.b2b.api.ContactApi;
import com.yuanyuan.b2b.api.ContactApi.ContactProfile;
import com.yuanyuan.b2b.api.ContactApi.UpdateContactCommand;
import com.yuanyuan.b2b.api.InquiryApi;
import com.yuanyuan.b2b.api.InquiryApi.MyInquiry;
import com.yuanyuan.b2b.api.InquiryApi.MyInquiryRow;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.OpportunityStatus.BuyerStatus;
import com.yuanyuan.chat.api.ChatBuyerApi;
import com.yuanyuan.chat.api.ChatCaller;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.B2bContactOnly;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 采购商账户：本人资料、询盘、报价。全部按会话里的联系人 id 查，不是本人的一律 404。 */
@Tag(name = "b2b-account")
@RestController
@RequestMapping("/api/b2b/v1/me")
@B2bFeature(B2bConfigController.ACCOUNT_FLAG)
@B2bContactOnly
class B2bMeController {

    static final int MAX_PAGE_SIZE = 50;

    static final B2bRateLimiter.Scene PROFILE = new B2bRateLimiter.Scene(
            "profile",
            Duration.ofMinutes(10),
            "web.rate.b2b-profile.per-ip",
            60,
            "web.rate.b2b-profile.per-subject",
            20);
    static final B2bRateLimiter.Scene PDF = new B2bRateLimiter.Scene(
            "quote-pdf",
            Duration.ofMinutes(10),
            "web.rate.b2b-quote-pdf.per-ip",
            120,
            "web.rate.b2b-quote-pdf.per-subject",
            60);

    private final ContactApi contacts;
    private final InquiryApi inquiries;
    private final ObjectProvider<BuyerQuoteApi> quotes;
    private final B2bRateLimiter limiter;
    private final ChatBuyerApi chat;
    private final FeatureFlags flags;

    B2bMeController(
            ContactApi contacts,
            InquiryApi inquiries,
            ObjectProvider<BuyerQuoteApi> quotes,
            B2bRateLimiter limiter,
            ChatBuyerApi chat,
            FeatureFlags flags) {
        this.contacts = contacts;
        this.inquiries = inquiries;
        this.quotes = quotes;
        this.limiter = limiter;
        this.chat = chat;
        this.flags = flags;
    }

    record MyProfile(
            String displayName,
            String email,
            @Schema(nullable = true) String phone,
            String company,
            @Schema(nullable = true) String market,
            @Schema(allowableValues = {"en", "zh"}) String language) {

        @Override
        public String toString() {
            return "MyProfile[]";
        }
    }

    /** 邮箱不可改，不收。 */
    record UpdateMyProfileRequest(
            @Schema(maxLength = 80) String displayName,
            @Schema(nullable = true, maxLength = 40) String phone,
            @Schema(maxLength = 160) String company,
            @Schema(nullable = true, maxLength = 120) String market,
            @Schema(allowableValues = {"en", "zh"}) String language) {

        @Override
        public String toString() {
            return "UpdateMyProfileRequest[]";
        }
    }

    /** @param itemTitles 按请求语言取的商品标题（提交时的快照） */
    record MyInquirySummary(
            String inquiryNo,
            InquiryType type,
            BuyerStatus status,
            Instant createdAt,
            List<String> itemTitles,
            boolean hasQuote) {}

    record MyInquiryPage(List<MyInquirySummary> items, long total) {}

    record MyInquiryItem(String slug, String refNo, LocalizedText title) {}

    record LocalizedText(String en, String zh) {}

    record MyInquiryAttachment(String fileName, long size) {

        @Override
        public String toString() {
            return "MyInquiryAttachment[size=" + size + "]";
        }
    }

    /**
     * @param total 两位小数的字符串
     * @param validUntil 纯日期 YYYY-MM-DD；没填为 null
     */
    record MyQuoteView(
            String quoteNo,
            int version,
            String currency,
            String total,
            Instant sentAt,
            @Schema(nullable = true) LocalDate validUntil,
            String pdfUrl) {}

    record MyInquiryDetail(
            String inquiryNo,
            InquiryType type,
            BuyerStatus status,
            Instant createdAt,
            String market,
            @Schema(nullable = true) String productNote,
            @Schema(nullable = true) String quantityNote,
            @Schema(nullable = true) String message,
            List<MyInquiryItem> items,
            List<MyInquiryAttachment> attachments,
            List<MyQuoteView> quotes,
            @Schema(nullable = true) String chatSessionId) {

        @Override
        public String toString() {
            return "MyInquiryDetail[inquiryNo=" + inquiryNo + "]";
        }
    }

    @Operation(summary = "本人资料")
    @GetMapping
    MyProfile me(HttpServletRequest http) {
        return view(contacts.profile(contactId(http)));
    }

    @Operation(summary = "修改本人资料（邮箱不可改）")
    @PutMapping
    MyProfile update(@RequestBody UpdateMyProfileRequest req, HttpServletRequest http) {
        long id = contactId(http);
        limiter.check(PROFILE, null, B2bArguments.contactSubject(id));
        return view(contacts.update(new UpdateContactCommand(
                id, req.displayName(), req.phone(), req.company(), req.market(), req.language())));
    }

    @Operation(summary = "我的询盘，新的在前")
    @GetMapping("/inquiries")
    MyInquiryPage inquiries(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http,
            Locale locale) {
        PageResult<MyInquiryRow> r =
                inquiries.myInquiries(contactId(http), new PageQuery(page, Math.min(size, MAX_PAGE_SIZE)));
        return new MyInquiryPage(
                r.items().stream()
                        .map(i -> new MyInquirySummary(
                                i.inquiryNo(),
                                i.type(),
                                i.status(),
                                i.createdAt(),
                                i.itemTitles().stream()
                                        .map(t -> text(t, locale))
                                        .toList(),
                                i.hasQuote()))
                        .toList(),
                r.total());
    }

    @Operation(summary = "询盘详情与发给本人的报价")
    @GetMapping("/inquiries/{inquiryNo}")
    MyInquiryDetail inquiry(@PathVariable String inquiryNo, HttpServletRequest http) {
        long id = contactId(http);
        MyInquiry q = inquiries.myInquiry(id, inquiryNo);
        BuyerQuoteApi api = quotes.getIfAvailable();
        return new MyInquiryDetail(
                q.inquiryNo(),
                q.type(),
                q.status(),
                q.createdAt(),
                q.market(),
                q.productNote(),
                q.quantityNote(),
                q.message(),
                q.items().stream()
                        .map(i -> new MyInquiryItem(
                                i.slug(),
                                i.refNo(),
                                i.title() == null
                                        ? new LocalizedText("", "")
                                        : new LocalizedText(
                                                i.title().en(), i.title().zh())))
                        .toList(),
                q.attachments().stream()
                        .map(a -> new MyInquiryAttachment(a.fileName(), a.size()))
                        .toList(),
                api == null
                        ? List.of()
                        : api.listForInquiry(id, q.inquiryNo()).stream()
                                .map(B2bMeController::view)
                                .toList(),
                ownChat(id, q.chatSessionId()));
    }

    /** 聊天开着、会话还在、且归本人才给：提交时的会话可能属于没登录的别人，也可能已匿名化。 */
    private String ownChat(long contactId, Long sessionId) {
        if (sessionId == null || !flags.isOn(B2bConfigController.CHAT_FLAG)) {
            return null;
        }
        try {
            chat.session(new ChatCaller(null, contactId), sessionId);
            return String.valueOf(sessionId);
        } catch (BizException e) {
            return null;
        }
    }

    /** 不声明 produces：出错时的错误体是 JSON，不能被内容协商挡掉。 */
    @Operation(
            summary = "下载发给本人的报价 PDF",
            responses =
                    @ApiResponse(
                            responseCode = "200",
                            content =
                                    @Content(
                                            mediaType = MediaType.APPLICATION_PDF_VALUE,
                                            schema = @Schema(type = "string", format = "binary"))))
    @GetMapping("/quotes/{quoteNo}/pdf")
    ResponseEntity<byte[]> pdf(@PathVariable String quoteNo, HttpServletRequest http) {
        long id = contactId(http);
        limiter.check(PDF, null, B2bArguments.contactSubject(id));
        BuyerQuoteApi api = quotes.getIfAvailable();
        QuotePdf pdf = (api == null ? Optional.<QuotePdf>empty() : api.pdf(id, quoteNo))
                .orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment()
                                .filename(pdf.fileName(), StandardCharsets.UTF_8)
                                .build()
                                .toString())
                .body(pdf.bytes());
    }

    private static long contactId(HttpServletRequest http) {
        return Auth.b2bContact(http).accountId();
    }

    private static MyProfile view(ContactProfile p) {
        return new MyProfile(p.displayName(), p.email(), p.phone(), p.company(), p.market(), p.language());
    }

    private static MyQuoteView view(BuyerQuote q) {
        return new MyQuoteView(
                q.quoteNo(),
                q.version(),
                q.total().currency().getCurrencyCode(),
                q.total().amount().toPlainString(),
                q.sentAt(),
                q.validUntil(),
                "/api/b2b/v1/me/quotes/" + q.quoteNo() + "/pdf");
    }

    private static String text(Bilingual t, Locale locale) {
        if (t == null) {
            return "";
        }
        boolean chinese = "zh".equals(locale.getLanguage());
        String first = chinese ? t.zh() : t.en();
        String second = chinese ? t.en() : t.zh();
        return first != null && !first.isBlank() ? first : second == null ? "" : second;
    }
}
