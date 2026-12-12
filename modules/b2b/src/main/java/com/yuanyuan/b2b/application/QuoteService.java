package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.BuyerQuoteApi;
import com.yuanyuan.b2b.api.OpportunityAction;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.api.ProductTradeAdminApi;
import com.yuanyuan.b2b.api.QuoteAdminApi;
import com.yuanyuan.b2b.domain.B2bIdentity;
import com.yuanyuan.b2b.domain.OpportunityActionPolicy;
import com.yuanyuan.b2b.domain.QuoteMath;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityAdminRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository;
import com.yuanyuan.b2b.infrastructure.ProductTradeRepository;
import com.yuanyuan.b2b.infrastructure.QuotePdfRenderer;
import com.yuanyuan.b2b.infrastructure.QuotePdfRenderer.Doc;
import com.yuanyuan.b2b.infrastructure.QuotePdfRenderer.Field;
import com.yuanyuan.b2b.infrastructure.QuoteRepository;
import com.yuanyuan.b2b.infrastructure.QuoteRepository.Content;
import com.yuanyuan.b2b.infrastructure.QuoteRepository.LineRow;
import com.yuanyuan.b2b.infrastructure.QuoteRepository.Row;
import com.yuanyuan.b2b.infrastructure.QuoteRepository.VersionRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.b2b.OpportunityStatusChanged;
import com.yuanyuan.events.b2b.QuoteSent;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 报价。加锁顺序：联系人 → 商机（保留的一条）→ 报价；商机行锁串行化同一商机的建版本、改与发送，所以版本号不会撞、发送后改不了。
 * PDF 按库里的数据当场生成（发送后数据锁定，两次内容一致），不写对象存储。
 */
@Service("b2bQuoteService")
class QuoteService implements QuoteAdminApi, BuyerQuoteApi {

    static final int MAX_LINES = 100;
    private static final int MAX_VALID_YEARS = 2;
    /** 同时渲染的 PDF 个数（后台与买家合计）。 */
    private static final int MAX_RENDERING = 4;

    private static final int TITLE = 300;
    private static final int REF = 32;
    private static final int UNIT = 20;
    private static final int TRADE_TERMS = 80;
    private static final int LEAD_TIME = 200;
    private static final int PAYMENT_TERMS = 300;
    private static final int REMARK = 1000;
    private static final String SELLER = "VoyageSeek LLC";
    private static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();

    private final Semaphore rendering = new Semaphore(MAX_RENDERING);
    private final QuoteRepository repo;
    private final OpportunityAccess access;
    private final OpportunityAdminRepository opportunityRepo;
    private final OpportunityRepository opportunities;
    private final ContactRepository contacts;
    private final ListingRepository listings;
    private final QuotePdfRenderer renderer;
    private final ShopMessages messages;
    private final B2bNumbers numbers;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    private final ProductTradeRepository trades;

    QuoteService(
            QuoteRepository repo,
            OpportunityAccess access,
            OpportunityAdminRepository opportunityRepo,
            OpportunityRepository opportunities,
            ContactRepository contacts,
            ListingRepository listings,
            QuotePdfRenderer renderer,
            ShopMessages messages,
            B2bNumbers numbers,
            IdGenerator ids,
            ApplicationEventPublisher events,
            Clock clock,
            ProductTradeRepository trades) {
        this.repo = repo;
        this.trades = trades;
        this.access = access;
        this.opportunityRepo = opportunityRepo;
        this.opportunities = opportunities;
        this.contacts = contacts;
        this.listings = listings;
        this.renderer = renderer;
        this.messages = messages;
        this.numbers = numbers;
        this.ids = ids;
        this.events = events;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 后台查询

    @Override
    @Transactional(readOnly = true)
    public List<QuoteView> list(String opportunityNo, B2bViewer viewer) {
        OpportunityAdminRepository.Row o = access.find(opportunityNo, viewer);
        return views(o, access.actions(o, viewer).contains(OpportunityAction.QUOTE));
    }

    /** 整组的报价；o 已核对过可见。 */
    List<QuoteView> views(OpportunityAdminRepository.Row o, boolean canQuote) {
        List<Row> rows = repo.ofGroup(o.id());
        Map<Long, List<LineRow>> lines = repo.lines(rows.stream().map(Row::id).toList()).stream()
                .collect(Collectors.groupingBy(LineRow::quoteId));
        return rows.stream()
                .map(r -> view(r, lines.getOrDefault(r.id(), List.of()), canQuote))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public QuoteView get(String opportunityNo, String quoteNo, B2bViewer viewer) {
        OpportunityAdminRepository.Row o = access.find(opportunityNo, viewer);
        Row r = ofOpportunity(repo.find(quoteNo).orElse(null), o.id());
        return view(r, repo.lines(List.of(r.id())), access.actions(o, viewer).contains(OpportunityAction.QUOTE));
    }

    // ---------------------------------------------------------------- 写

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public String create(CreateQuoteCommand cmd, B2bViewer viewer) {
        return guarded(() -> doCreate(cmd, viewer));
    }

    private String doCreate(CreateQuoteCommand cmd, B2bViewer viewer) {
        OpportunityAdminRepository.Row found = access.find(cmd.opportunityNo(), viewer);
        long contactId = cmd.contactId() == null ? found.contactId() : cmd.contactId();
        requireContactOf(found, contactId, false);
        ContactRow contact = lockContact(contactId);
        OpportunityAdminRepository.Row o = access.lock(cmd.opportunityNo(), viewer);
        access.require(o, viewer, OpportunityAction.QUOTE);
        requireContactOf(o, contactId, true);
        List<VersionRow> versions = repo.versionsLocking(o.id());
        if (versions.stream().anyMatch(v -> "DRAFT".equals(v.status()))) {
            throw new BizException(B2bError.B2B_QUOTE_DRAFT_EXISTS);
        }
        int versionNo = versions.stream().mapToInt(VersionRow::versionNo).max().orElse(0) + 1;
        Checked c = check(cmd.content(), contact);
        LocalDateTime now = now();
        long id = ids.nextId();
        String quoteNo = numbers.quoteNo();
        repo.insert(id, quoteNo, o.id(), contactId, versionNo, c.content(), viewer.staffId(), now);
        replaceLines(id, c.lines(), now);
        opportunityRepo.followed(o.id(), now);
        event(o.id(), viewer.staffId(), id, quoteNo, versionNo, "CREATED", now);
        return quoteNo;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void update(UpdateQuoteCommand cmd, B2bViewer viewer) {
        guarded(() -> {
            doUpdate(cmd, viewer);
            return null;
        });
    }

    private void doUpdate(UpdateQuoteCommand cmd, B2bViewer viewer) {
        // 先按普通读找到收件人，按“联系人 → 商机 → 报价”锁；锁住之后全部按当前读重判
        OpportunityAdminRepository.Row found = access.find(cmd.opportunityNo(), viewer);
        Row before = ofOpportunity(repo.find(cmd.quoteNo()).orElse(null), found.id());
        requireDraft(before);
        long contactId = cmd.contactId() == null ? before.contactId() : cmd.contactId();
        requireContactOf(found, contactId, false);
        ContactRow contact = lockContact(contactId);
        OpportunityAdminRepository.Row o = access.lock(cmd.opportunityNo(), viewer);
        Row q = ofOpportunity(repo.lock(cmd.quoteNo()).orElse(null), o.id());
        requireDraft(q);
        access.require(o, viewer, OpportunityAction.QUOTE);
        OpportunityAccess.requireVersion(q.version(), cmd.version());
        if (cmd.contactId() == null && q.contactId() != contactId) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        requireContactOf(o, contactId, true);
        Checked c = check(cmd.content(), contact);
        LocalDateTime now = now();
        OpportunityAccess.changed(repo.update(q.id(), q.version(), contactId, c.content(), viewer.staffId(), now));
        replaceLines(q.id(), c.lines(), now);
        opportunityRepo.followed(o.id(), now);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void deleteDraft(String opportunityNo, String quoteNo, int version, B2bViewer viewer) {
        guarded(() -> {
            doDeleteDraft(opportunityNo, quoteNo, version, viewer);
            return null;
        });
    }

    private void doDeleteDraft(String opportunityNo, String quoteNo, int version, B2bViewer viewer) {
        OpportunityAdminRepository.Row o = access.lock(opportunityNo, viewer);
        Row q = ofOpportunity(repo.lock(quoteNo).orElse(null), o.id());
        requireDraft(q);
        access.require(o, viewer, OpportunityAction.QUOTE);
        OpportunityAccess.requireVersion(q.version(), version);
        OpportunityAccess.changed(repo.deleteDraft(q.id(), version));
        event(o.id(), viewer.staffId(), q.id(), q.quoteNo(), q.versionNo(), "DELETED", now());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void send(String opportunityNo, String quoteNo, int version, B2bViewer viewer) {
        guarded(() -> {
            doSend(opportunityNo, quoteNo, version, viewer);
            return null;
        });
    }

    private void doSend(String opportunityNo, String quoteNo, int version, B2bViewer viewer) {
        // 先按普通读找到收件人，按“联系人 → 商机 → 报价”锁；锁住之后全部按当前读重判
        OpportunityAdminRepository.Row found = access.find(opportunityNo, viewer);
        long contactId =
                ofOpportunity(repo.find(quoteNo).orElse(null), found.id()).contactId();
        ContactRow contact = lockContact(contactId);
        OpportunityAdminRepository.Row o = access.lock(opportunityNo, viewer);
        Row q = ofOpportunity(repo.lock(quoteNo).orElse(null), o.id());
        requireDraft(q);
        access.require(o, viewer, OpportunityAction.QUOTE);
        OpportunityAccess.requireVersion(q.version(), version);
        if (q.contactId() != contactId) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
        LocalDateTime now = now();
        requireComplete(q);
        OpportunityAccess.changed(repo.markSent(
                q.id(), q.version(), blankToNull(contact.companyName()), contact.language(), viewer.staffId(), now));
        contacts.touch(contactId, now);
        event(o.id(), viewer.staffId(), q.id(), q.quoteNo(), q.versionNo(), "SENT", now);
        OpportunityStatus from = OpportunityAccess.status(o);
        OpportunityStatus to = OpportunityActionPolicy.afterQuoteSent(from);
        if (to == from) {
            opportunityRepo.followed(o.id(), now);
        } else {
            OpportunityAccess.changed(
                    opportunityRepo.updateStatus(o.id(), o.version(), to.name(), null, null, o.nextFollowAt(), now));
            opportunities.insertEvent(
                    ids.nextId(),
                    o.id(),
                    "STATUS",
                    "SYSTEM",
                    null,
                    null,
                    from.name(),
                    to.name(),
                    meta(Map.of("by", "QUOTE")),
                    null,
                    now);
            events.publishEvent(new OpportunityStatusChanged(
                    DomainEvent.newEventId(),
                    o.opportunityNo(),
                    clock.instant(),
                    from.name(),
                    to.name(),
                    0L,
                    B2bIdentity.CODE));
        }
        events.publishEvent(new QuoteSent(
                DomainEvent.newEventId(),
                q.quoteNo(),
                clock.instant(),
                o.opportunityNo(),
                q.versionNo(),
                contactId,
                viewer.staffId(),
                B2bIdentity.CODE));
    }

    /**
     * 收件人须是这条商机的主联系人或某条询盘的联系人，否则一律 400。加锁之前先按普通读判一次：不是这条商机的不去碰，
     * 不让返回看出某个联系人存不存在、有没有匿名化；锁住商机之后再按当前读复核（locking）。
     */
    private void requireContactOf(OpportunityAdminRepository.Row o, long contactId, boolean locking) {
        if (contactId != o.contactId()
                && !(locking
                                ? opportunityRepo.contactIdsLocking(o.id())
                                : opportunityRepo.contactIds(List.of(o.opportunityNo())))
                        .contains(contactId)) {
            throw B2bFields.invalid("contactId");
        }
    }

    /** 与采购商更正、合并互相等锁（死锁、等锁超时）：让页面刷新重试。 */
    private static <T> T guarded(Supplier<T> work) {
        try {
            return work.get();
        } catch (PessimisticLockingFailureException e) {
            throw new BizException(B2bError.B2B_CONFLICT);
        }
    }

    private ContactRow lockContact(long contactId) {
        ContactRow c = contacts.lock(contactId).orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        if (OpportunityService.anonymized(c)) {
            throw new BizException(B2bError.B2B_CONTACT_ANONYMIZED);
        }
        return c;
    }

    /** 报价属于这条商机的整组，否则 B2B_NOT_FOUND。 */
    private static Row ofOpportunity(Row q, long opportunityId) {
        if (q == null || (q.rootId() != opportunityId && q.opportunityId() != opportunityId)) {
            throw new BizException(B2bError.B2B_NOT_FOUND);
        }
        return q;
    }

    private static void requireDraft(Row q) {
        if (q.sent()) {
            throw new BizException(B2bError.B2B_QUOTE_LOCKED);
        }
    }

    private void requireComplete(Row q) {
        List<String> missing = new ArrayList<>();
        if (repo.lines(List.of(q.id())).isEmpty()) {
            missing.add("lines");
        }
        if (q.tradeTerms() == null) {
            missing.add("tradeTerms");
        }
        if (q.validUntil() == null || q.validUntil().isBefore(LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE))) {
            missing.add("validUntil");
        }
        if (!missing.isEmpty()) {
            throw new BizException(
                    B2bError.B2B_QUOTE_INCOMPLETE,
                    MessageText.of(B2bError.B2B_QUOTE_INCOMPLETE),
                    Map.of("fields", List.copyOf(missing)));
        }
    }

    private record Checked(Content content, List<LineRow> lines) {}

    /**
     * 校验报价内容并算行金额与总额：币种只收 USD，行数不超过 MAX_LINES（100），有效期不得晚于业务日今天加 2 年。
     * 每行校验数量、单价（QuoteMath 规则）与关联展示商品存在，文本按长度上限收；总额算不出按 lines 非法。
     * 不合格一律抛 COMMON_INVALID_ARGUMENT 并带字段名；公司名与语言取自联系人；不写库。
     */
    private Checked check(QuoteContent in, ContactRow contact) {
        if (in == null) {
            throw B2bFields.invalid("content");
        }
        // Money 目前只支持 USD（总纲 §11），别的币种在入口就拒绝
        if (!Money.USD.getCurrencyCode().equals(in.currency())) {
            throw B2bFields.invalid("currency");
        }
        Currency currency = Money.USD;
        if (in.lines().size() > MAX_LINES) {
            throw B2bFields.invalid("lines");
        }
        if (in.validUntil() != null
                && in.validUntil()
                        .isAfter(LocalDate.ofInstant(clock.instant(), BUSINESS_ZONE)
                                .plusYears(MAX_VALID_YEARS))) {
            throw B2bFields.invalid("validUntil");
        }
        List<LineRow> lines = new ArrayList<>();
        List<Money> amounts = new ArrayList<>();
        for (int i = 0; i < in.lines().size(); i++) {
            QuoteLineInput l = in.lines().get(i);
            String at = "lines[" + i + "].";
            if (l == null || !QuoteMath.validQuantity(l.quantity())) {
                throw B2bFields.invalid(at + "quantity");
            }
            if (!QuoteMath.validUnitPrice(l.unitPrice())) {
                throw B2bFields.invalid(at + "unitPrice");
            }
            if (l.listingId() != null && listings.find(l.listingId()).isEmpty()) {
                throw B2bFields.invalid(at + "listingId");
            }
            Money amount = QuoteMath.lineTotal(l.unitPrice(), l.quantity(), currency);
            amounts.add(amount);
            lines.add(new LineRow(
                    0,
                    i,
                    l.listingId(),
                    B2bFields.line(at + "refNo", l.refNo(), REF, false),
                    B2bFields.line(at + "title", l.title(), TITLE, true),
                    l.quantity(),
                    B2bFields.line(at + "unit", l.unit(), UNIT, false),
                    l.unitPrice(),
                    amount.amount()));
        }
        Money total;
        try {
            total = QuoteMath.total(amounts, currency);
        } catch (IllegalArgumentException e) {
            throw B2bFields.invalid("lines");
        }
        return new Checked(
                new Content(
                        blankToNull(contact.companyName()),
                        currency.getCurrencyCode(),
                        total.amount(),
                        B2bFields.line("tradeTerms", in.tradeTerms(), TRADE_TERMS, false),
                        in.validUntil(),
                        B2bFields.line("leadTime", in.leadTime(), LEAD_TIME, false),
                        B2bFields.line("paymentTerms", in.paymentTerms(), PAYMENT_TERMS, false),
                        B2bFields.text("remark", in.remark(), REMARK, false),
                        contact.language()),
                lines);
    }

    private void replaceLines(long quoteId, List<LineRow> lines, LocalDateTime now) {
        repo.replaceLines(quoteId, lines, lines.stream().map(l -> ids.nextId()).toList(), now);
    }

    private void event(
            long opportunityId,
            long operatorId,
            long quoteId,
            String quoteNo,
            int versionNo,
            String action,
            LocalDateTime now) {
        opportunities.insertEvent(
                ids.nextId(),
                opportunityId,
                "QUOTE",
                "STAFF",
                operatorId,
                quoteId,
                null,
                null,
                meta(Map.of("quoteNo", quoteNo, "version", String.valueOf(versionNo), "action", action)),
                null,
                now);
    }

    private QuoteView view(Row r, List<LineRow> lines, boolean canQuote) {
        Currency currency = Currency.getInstance(r.currency());
        // b2b-#44：低于底价只给提示（布尔），不给数值
        Map<Long, List<BigDecimal>> floors = trades.floorsByListing(
                lines.stream()
                        .map(LineRow::listingId)
                        .filter(java.util.Objects::nonNull)
                        .distinct()
                        .toList(),
                r.currency());
        return new QuoteView(
                r.quoteNo(),
                r.versionNo(),
                r.version(),
                r.opportunityNo(),
                r.contactId(),
                r.sent(),
                canQuote && !r.sent(),
                Money.of(r.total(), currency),
                r.tradeTerms(),
                r.validUntil(),
                r.leadTime(),
                r.paymentTerms(),
                r.remark(),
                r.language(),
                lines.stream()
                        .map(l -> new QuoteLineView(
                                l.listingId(),
                                l.refNo(),
                                l.title(),
                                l.quantity(),
                                l.unit(),
                                plain(l.unitPrice()),
                                Money.of(l.lineTotal(), currency),
                                l.listingId() != null
                                        && ProductTradeAdminApi.below(
                                                floors.getOrDefault(l.listingId(), List.of()), l.unitPrice())))
                        .toList(),
                r.sentAt() == null ? null : r.sentAt().toInstant(ZoneOffset.UTC),
                r.updatedAt().toInstant(ZoneOffset.UTC));
    }

    /** 去掉多余的 0，至少 2 位小数。 */
    private static BigDecimal plain(BigDecimal price) {
        BigDecimal s = price.stripTrailingZeros();
        return s.scale() < 2 ? s.setScale(2) : s;
    }

    // ---------------------------------------------------------------- PDF

    @Override
    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    public QuotePdf pdf(String opportunityNo, String quoteNo, B2bViewer viewer) {
        OpportunityAdminRepository.Row o = access.find(opportunityNo, viewer);
        Row r = ofOpportunity(repo.find(quoteNo).orElse(null), o.id());
        String company = r.sent()
                ? r.buyerCompany()
                : contacts.find(r.contactId())
                        .map(c -> blankToNull(c.companyName()))
                        .orElse(null);
        return render(r, company);
    }

    @Override
    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    public Optional<QuotePdf> pdf(long contactId, String quoteNo) {
        return repo.sentTo(contactId, quoteNo == null ? "" : quoteNo).map(r -> render(r, r.buyerCompany()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<BuyerQuote> listForInquiry(long contactId, String inquiryNo) {
        return repo.sentForInquiry(contactId, inquiryNo == null ? "" : inquiryNo).stream()
                .map(r -> new BuyerQuote(
                        r.quoteNo(),
                        r.versionNo(),
                        Money.of(r.total(), Currency.getInstance(r.currency())),
                        r.sentAt().toInstant(ZoneOffset.UTC),
                        r.validUntil()))
                .toList();
    }

    private QuotePdf render(Row r, String company) {
        Locale locale = "zh".equals(r.language()) ? Locale.SIMPLIFIED_CHINESE : Locale.US;
        LocalDate date = LocalDate.ofInstant(
                r.sentAt() == null ? clock.instant() : r.sentAt().toInstant(ZoneOffset.UTC), BUSINESS_ZONE);
        List<QuotePdfRenderer.Row> rows = repo.lines(List.of(r.id())).stream()
                .map(l -> new QuotePdfRenderer.Row(List.of(
                        orEmpty(l.refNo()),
                        l.title(),
                        number("#,##0", BigDecimal.valueOf(l.quantity())),
                        orEmpty(l.unit()),
                        number("#,##0.00##", l.unitPrice()),
                        number("#,##0.00", l.lineTotal()))))
                .toList();
        List<Field> head = List.of(
                new Field(text("no", locale), r.quoteNo()),
                new Field(text("version", locale), String.valueOf(r.versionNo())),
                new Field(text("date", locale), date.toString()),
                new Field(
                        text("validUntil", locale),
                        r.validUntil() == null ? null : r.validUntil().toString()),
                new Field(text("to", locale), company));
        List<Field> terms = List.of(
                new Field(text("tradeTerms", locale), r.tradeTerms()),
                new Field(text("leadTime", locale), r.leadTime()),
                new Field(text("paymentTerms", locale), r.paymentTerms()),
                new Field(text("remark", locale), r.remark()));
        Doc doc = new Doc(
                text("title", locale),
                SELLER,
                head,
                List.of(
                        text("col.ref", locale),
                        text("col.item", locale),
                        text("col.qty", locale),
                        text("col.unit", locale),
                        text("col.price", locale, r.currency()),
                        text("col.amount", locale, r.currency())),
                rows,
                new Field(text("total", locale), r.currency() + " " + number("#,##0.00", r.total())),
                terms,
                r.sent() ? null : text("draft", locale),
                // 页码由排版时填
                text("page", locale, "{0}", "{1}"));
        if (!rendering.tryAcquire()) {
            throw new BizException(CommonError.COMMON_RATE_LIMITED);
        }
        try {
            return new QuotePdf(r.quoteNo() + ".pdf", renderer.render(doc));
        } finally {
            rendering.release();
        }
    }

    private String text(String key, Locale locale, String... args) {
        String full = "B2B_QUOTE_PDF." + key;
        return messages.text(full, List.of(args), full, locale);
    }

    private static String number(String pattern, BigDecimal v) {
        return new DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.US)).format(v);
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String meta(Map<String, String> m) {
        return B2bJson.JSON.writeValueAsString(new TreeMap<>(m));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
    }
}
