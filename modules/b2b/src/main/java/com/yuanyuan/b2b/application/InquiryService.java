package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.B2bError;
import com.yuanyuan.b2b.api.Bilingual;
import com.yuanyuan.b2b.api.InquiryApi;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.OpportunityQueue;
import com.yuanyuan.b2b.api.OpportunityStatus;
import com.yuanyuan.b2b.api.SubmitInquiryCommand;
import com.yuanyuan.b2b.application.OpportunityAssigner.Assignment;
import com.yuanyuan.b2b.application.StaffDirectory.Roster;
import com.yuanyuan.b2b.domain.B2bIdentity;
import com.yuanyuan.b2b.domain.CompanyDedup;
import com.yuanyuan.b2b.domain.SlugRules;
import com.yuanyuan.b2b.infrastructure.AttachmentRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository;
import com.yuanyuan.b2b.infrastructure.ContactRepository.ContactRow;
import com.yuanyuan.b2b.infrastructure.InquiryRepository;
import com.yuanyuan.b2b.infrastructure.InquiryRepository.ItemRow;
import com.yuanyuan.b2b.infrastructure.InquiryRepository.MineRow;
import com.yuanyuan.b2b.infrastructure.InquiryRepository.NewInquiry;
import com.yuanyuan.b2b.infrastructure.InquiryRepository.QuoteRow;
import com.yuanyuan.b2b.infrastructure.InquiryRepository.ReceiptRow;
import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ListingRow;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository.NewOpportunity;
import com.yuanyuan.b2b.infrastructure.OpportunityRepository.OpportunityRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.b2b.InquirySubmitted;
import com.yuanyuan.events.b2b.OpportunityCreated;
import com.yuanyuan.events.b2b.OpportunityMovedToSales;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Currency;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 询盘提交与采购商查询（设计 22-B2B 贸易站 §5.1–5.3）。
 *
 * <p>并发靠唯一键：幂等键、联系人邮箱、公司去重键、商机的会话号。先普通读、没有就插入；被别人抢先（DuplicateKeyException）时整个事务回滚重来，
 * 重来时就能读到赢家提交的行，输的一方不留下公司或联系人。
 *
 * <p>加锁顺序：公司 → 联系人 → 同会话的商机 → 附件 → 轮转锁行（最后，持有最短）。员工名单在事务外先读。
 */
@Service
class InquiryService implements InquiryApi {

    static final int MAX_SLUGS = 30;
    static final Duration CHAT_MERGE_WINDOW = Duration.ofHours(24);
    private static final int ATTEMPTS = 5;
    private static final int MYSQL_LOCK_WAIT_TIMEOUT = 1205;
    private static final Logger log = LoggerFactory.getLogger(InquiryService.class);
    private static final int MAX_MERGE_HOPS = 10;
    private static final Pattern REQUEST_ID = Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final Set<String> UTM_KEYS = Set.of("source", "medium", "campaign", "term", "content");

    private final InquiryRepository inquiries;
    private final ContactRepository contacts;
    private final OpportunityRepository opportunities;
    private final AttachmentRepository attachments;
    private final ListingRepository listings;
    private final OpportunityAssigner assigner;
    private final StaffDirectory staff;
    private final B2bSecrets secrets;
    private final B2bNumbers numbers;
    private final B2bSettings settings;
    private final ShopMessages messages;
    private final IdGenerator ids;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final TransactionTemplate tx;

    InquiryService(
            InquiryRepository inquiries,
            ContactRepository contacts,
            OpportunityRepository opportunities,
            AttachmentRepository attachments,
            ListingRepository listings,
            OpportunityAssigner assigner,
            StaffDirectory staff,
            B2bSecrets secrets,
            B2bNumbers numbers,
            B2bSettings settings,
            ShopMessages messages,
            IdGenerator ids,
            ApplicationEventPublisher events,
            Clock clock,
            PlatformTransactionManager txManager) {
        this.inquiries = inquiries;
        this.contacts = contacts;
        this.opportunities = opportunities;
        this.attachments = attachments;
        this.listings = listings;
        this.assigner = assigner;
        this.staff = staff;
        this.secrets = secrets;
        this.numbers = numbers;
        this.settings = settings;
        this.messages = messages;
        this.ids = ids;
        this.events = events;
        this.clock = clock;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 校验、清洗后的提交。 */
    private record Form(
            String requestId,
            InquirySource source,
            InquiryType type,
            String company,
            String contactName,
            String email,
            String phone,
            String market,
            String quantityNote,
            String message,
            String productNote,
            List<String> slugs,
            List<String> uploadTokens,
            String language,
            String sourcePage,
            Map<String, String> utm,
            String consentVersion,
            Long contactId,
            Long chatSessionId,
            String fingerprint) {}

    /**
     * 后台手工建（来源 MANUAL）。
     *
     * @param ownerId 指定的负责人；null = 按分派规则
     */
    record Manual(long operatorId, Long ownerId) {}

    @Override
    public Optional<InquiryReceipt> findReplay(SubmitInquiryCommand cmd) {
        return replay(check(cmd));
    }

    @Override
    public InquiryReceipt submit(SubmitInquiryCommand cmd) {
        return submit(cmd, null);
    }

    /** @param manual 后台手工建才有 */
    InquiryReceipt submit(SubmitInquiryCommand cmd, Manual manual) {
        Form f = check(cmd);
        Optional<InquiryReceipt> replay = replay(f);
        if (replay.isPresent()) {
            return replay.get();
        }
        Roster roster = f.type().queue() == OpportunityQueue.SALES ? staff.roster() : null;
        for (int i = 1; ; i++) {
            try {
                return tx.execute(st -> replay(f).orElseGet(() -> create(f, roster, manual)));
            } catch (DuplicateKeyException | PessimisticLockingFailureException | ChangedMeanwhileException e) {
                // 锁等待超时不重试（已经等了很久）；死锁与唯一键冲突退避一下再来
                if (i >= ATTEMPTS || lockWaitTimeout(e)) {
                    log.warn(
                            "b2b inquiry not saved after {} attempts: cause={}",
                            i,
                            e.getClass().getSimpleName());
                    throw new BizException(CommonError.COMMON_UNAVAILABLE);
                }
                backoff(i);
            }
        }
    }

    /** 读到之后、锁住之前变了（联系人被匿名化、邮箱被更正、公司改名）：整体重来。 */
    private static final class ChangedMeanwhileException extends RuntimeException {}

    private static boolean lockWaitTimeout(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SQLException s && s.getErrorCode() == MYSQL_LOCK_WAIT_TIMEOUT) {
                return true;
            }
        }
        return false;
    }

    private static void backoff(int attempt) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(10, 40L * attempt));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(CommonError.COMMON_UNAVAILABLE);
        }
    }

    private Optional<InquiryReceipt> replay(Form f) {
        ReceiptRow r = inquiries.findByRequestId(f.requestId()).orElse(null);
        if (r == null) {
            return Optional.empty();
        }
        if (!f.fingerprint().equals(r.requestFingerprint())) {
            throw new BizException(CommonError.COMMON_IDEMPOTENCY_KEY_REUSED);
        }
        return Optional.of(new InquiryReceipt(r.inquiryNo(), r.opportunityNo()));
    }

    /**
     * 在事务内落一条询盘（submit 已按 requestId 幂等）：已登录的归本人，否则按邮箱哈希找联系人；找不到就按公司去重键找或新建公司，再建联系人（个人信息加密存）。
     * 联系人或公司在锁到前变了抛 ChangedMeanwhileException 让外层重来；所选商品只取已发布的；上传附件按 token 绑定（24 小时内上传、未绑定），失败抛 B2B_UPLOAD_INVALID。
     * 带聊天会话的并入该会话未关闭的商机（表单只在商机生成 24 小时内），否则新建商机并分派（后台手工指定负责人优先）；销售类询盘并入 OTHER 队列商机时升为 SALES。
     * 写商机 INQUIRY 时间线，发 InquirySubmitted 事件；新建商机另发 OpportunityCreated，升队列另发 OpportunityMovedToSales。
     */
    private InquiryReceipt create(Form f, Roster roster, Manual manual) {
        LocalDateTime now = now();
        ContactRow existing = existingContact(f).orElse(null);
        boolean signedIn = f.source() != InquirySource.MANUAL
                && existing != null
                && Long.valueOf(existing.id()).equals(f.contactId())
                && existing.active();
        ContactIds who = contactOf(f, existing, now);
        long contactId = who.contactId();
        long companyId = who.companyId();

        Map<String, ListingRow> published = listings.publishedBySlugs(f.slugs()).stream()
                .collect(Collectors.toMap(ListingRow::slug, Function.identity()));
        List<ListingRow> chosen =
                f.slugs().stream().map(published::get).filter(x -> x != null).toList();
        OpportunityRow current = openOpportunityOfChat(f, now).orElse(null);
        long opportunityId = current == null ? ids.nextId() : current.id();
        String opportunityNo = current == null ? numbers.opportunityNo() : current.opportunityNo();

        long inquiryId = ids.nextId();
        String inquiryNo = numbers.inquiryNo();
        insertInquiry(f, existing, signedIn, inquiryId, inquiryNo, contactId, companyId, opportunityId, published, now);
        insertItems(inquiryId, chosen, now);
        bindUploads(f, inquiryId, now);

        if (current == null) {
            createOpportunity(f, opportunityId, opportunityNo, contactId, companyId, chosen, roster, manual, now);
        } else {
            opportunities.touch(opportunityId, now);
            if (f.type().queue() == OpportunityQueue.SALES
                    && OpportunityQueue.OTHER.name().equals(current.queue())) {
                moveToSales(f, current, chosen, roster, now);
            }
        }
        inquiryRecorded(
                f, manual, signedIn, contactId, opportunityId, opportunityNo, inquiryId, inquiryNo, current, now);
        return new InquiryReceipt(inquiryNo, opportunityNo);
    }

    /** create 落下的联系人与公司。 */
    private record ContactIds(long contactId, long companyId) {}

    /** 联系人：没有就按公司去重键找或建公司、再建联系人（个人信息加密）；已有的刷新活跃时间，读到后邮箱被更正的抛 ChangedMeanwhileException。 */
    private ContactIds contactOf(Form f, ContactRow existing, LocalDateTime now) {
        long contactId;
        long companyId;
        if (existing == null) {
            companyId = company(f.company(), f.email(), f.market(), now);
            contactId = ids.nextId();
            contacts.insert(
                    contactId,
                    companyId,
                    secrets.emailHash(f.email()),
                    secrets.encrypt(f.email()),
                    secrets.encrypt(f.contactName()),
                    secrets.encrypt(f.phone()),
                    f.market(),
                    f.language(),
                    f.consentVersion(),
                    now);
        } else {
            contactId = existing.id();
            companyId = existing.companyId();
            // 读到之后邮箱被更正的重来：按旧邮箱找到的已经不是这位提交者
            if (contacts.touch(contactId, existing.emailCipher(), now) == 0) {
                throw new ChangedMeanwhileException();
            }
        }
        return new ContactIds(contactId, companyId);
    }

    /** 写询盘行：留言、数量、商品备注与资料差异加密存。 */
    private void insertInquiry(
            Form f,
            ContactRow existing,
            boolean signedIn,
            long inquiryId,
            String inquiryNo,
            long contactId,
            long companyId,
            long opportunityId,
            Map<String, ListingRow> published,
            LocalDateTime now) {
        inquiries.insert(
                new NewInquiry(
                        inquiryId,
                        inquiryNo,
                        f.requestId(),
                        f.fingerprint(),
                        contactId,
                        companyId,
                        opportunityId,
                        f.source().name(),
                        f.type().name(),
                        f.market(),
                        secrets.encrypt(f.quantityNote()),
                        secrets.encrypt(f.message()),
                        secrets.encrypt(productNote(f, published.keySet())),
                        secrets.encrypt(diff(f, existing)),
                        f.language(),
                        f.sourcePage(),
                        f.utm().isEmpty() ? null : B2bJson.JSON.writeValueAsString(f.utm()),
                        f.chatSessionId(),
                        signedIn,
                        f.consentVersion()),
                now);
    }

    /** 写询盘商品行：按提交顺序，标题取展示内容的双语标题。 */
    private void insertItems(long inquiryId, List<ListingRow> chosen, LocalDateTime now) {
        for (int i = 0; i < chosen.size(); i++) {
            ListingRow l = chosen.get(i);
            String title = B2bJson.write(B2bJson.readContent(l.content()).title());
            inquiries.insertItem(
                    ids.nextId(),
                    new ItemRow(
                            inquiryId,
                            i,
                            l.id(),
                            l.categoryId(),
                            l.slug(),
                            l.refNo(),
                            title == null ? B2bJson.write(new Bilingual("", "")) : title),
                    now);
        }
    }

    /** 按上传 token 绑定附件（24 小时内上传、未绑定），有一个绑不上抛 B2B_UPLOAD_INVALID。 */
    private void bindUploads(Form f, long inquiryId, LocalDateTime now) {
        for (String token : f.uploadTokens()) {
            if (attachments.bind(
                            secrets.uploadTokenHash(token), inquiryId, now.minus(AttachmentService.UNBOUND_TTL), now)
                    == 0) {
                throw new BizException(B2bError.B2B_UPLOAD_INVALID);
            }
        }
    }

    /** 写商机 INQUIRY 时间线并发 InquirySubmitted。 */
    private void inquiryRecorded(
            Form f,
            Manual manual,
            boolean signedIn,
            long contactId,
            long opportunityId,
            String opportunityNo,
            long inquiryId,
            String inquiryNo,
            OpportunityRow current,
            LocalDateTime now) {
        opportunities.insertEvent(
                ids.nextId(),
                opportunityId,
                "INQUIRY",
                manual != null ? "STAFF" : f.source() == InquirySource.MANUAL ? "SYSTEM" : "BUYER",
                manual != null ? (Long) manual.operatorId() : f.source() == InquirySource.MANUAL ? null : contactId,
                inquiryId,
                null,
                null,
                meta(Map.of("inquiryNo", inquiryNo, "source", f.source().name(), "signedIn", String.valueOf(signedIn))),
                null,
                now);
        events.publishEvent(new InquirySubmitted(
                DomainEvent.newEventId(),
                inquiryNo,
                clock.instant(),
                opportunityNo,
                contactId,
                f.source().name(),
                f.type().name(),
                current == null,
                f.chatSessionId(),
                B2bIdentity.CODE));
    }

    private void createOpportunity(
            Form f,
            long opportunityId,
            String opportunityNo,
            long contactId,
            long companyId,
            List<ListingRow> chosen,
            Roster roster,
            Manual manual,
            LocalDateTime now) {
        Long categoryId = chosen.isEmpty() ? null : chosen.getFirst().categoryId();
        Assignment owner = manual != null && manual.ownerId() != null
                ? new Assignment(manual.ownerId(), OpportunityAssigner.By.MANUAL)
                : roster == null ? null : assigner.assign(categoryId, roster, now);
        // 会话号唯一（一个会话最多一条商机）：这个会话已有的那条关闭了或超过 24 小时，新的一条就不再占用它
        Long chat = f.chatSessionId() != null
                        && opportunities.findIdByChatSession(f.chatSessionId()).isEmpty()
                ? f.chatSessionId()
                : null;
        opportunities.insert(
                new NewOpportunity(
                        opportunityId,
                        opportunityNo,
                        contactId,
                        companyId,
                        f.type().queue().name(),
                        f.type().name(),
                        owner == null ? null : owner.staffId(),
                        f.source().name(),
                        f.market(),
                        categoryId,
                        chat),
                now);
        assignedEvent(opportunityId, owner, now);
        events.publishEvent(new OpportunityCreated(
                DomainEvent.newEventId(),
                opportunityNo,
                clock.instant(),
                f.type().queue().name(),
                f.source().name(),
                f.type().name(),
                owner == null ? null : owner.staffId(),
                B2bIdentity.CODE));
    }

    /** 已登录的归本人；否则按邮箱找。 */
    private Optional<ContactRow> existingContact(Form f) {
        if (f.contactId() != null) {
            Optional<ContactRow> own = contacts.find(f.contactId()).filter(ContactRow::active);
            if (own.isPresent()) {
                return own;
            }
        }
        return contacts.findByEmailHash(secrets.emailHash(f.email()));
    }

    private long company(String name, String email, String market, LocalDateTime now) {
        String key = CompanyDedup.key(name, email).map(secrets::companyKeyHash).orElse(null);
        if (key != null) {
            Optional<Long> found = contacts.findCompanyByDedupKey(key);
            if (found.isPresent()) {
                // 锁住再加入：与“只有本人时改公司名”串行，改了名（去重键变了）就重来
                if (!contacts.lockCompany(found.get()).equals(Optional.of(key))) {
                    throw new ChangedMeanwhileException();
                }
                return found.get();
            }
        }
        long id = ids.nextId();
        contacts.insertCompany(id, name, market, key, now);
        return id;
    }

    /**
     * 并入哪条商机：先看会话原来的那条（被合并过就跟到保留的一条），不能并入再看同会话后来另建的，都不行才新建。没关闭的才并入；
     * 聊天不限时间，表单只在那条生成后 24 小时内并入。会话原来的那条一直锁着，所以同一会话的并发提交在这里串行。
     */
    private Optional<OpportunityRow> openOpportunityOfChat(Form f, LocalDateTime now) {
        if (f.chatSessionId() == null) {
            return Optional.empty();
        }
        Optional<OpportunityRow> row =
                opportunities.findIdByChatSession(f.chatSessionId()).flatMap(opportunities::lock);
        if (row.isEmpty()) {
            return row;
        }
        LocalDateTime createdAt = row.get().createdAt();
        for (int i = 0; i < MAX_MERGE_HOPS && row.isPresent() && row.get().mergedInto() != null; i++) {
            row = opportunities.lock(row.get().mergedInto());
        }
        Optional<OpportunityRow> original = row.filter(o -> joinable(f, o, createdAt, now));
        return original.isPresent()
                ? original
                : opportunities.lockByInquiryChat(f.chatSessionId()).stream()
                        .filter(o -> joinable(f, o, o.createdAt(), now))
                        .findFirst();
    }

    private static boolean joinable(Form f, OpportunityRow o, LocalDateTime createdAt, LocalDateTime now) {
        return o.mergedInto() == null
                && !OpportunityStatus.valueOf(o.status()).closed()
                && (f.source() == InquirySource.CHAT
                        || createdAt.plus(CHAT_MERGE_WINDOW).isAfter(now));
    }

    /** 销售类询盘并进 OTHER 队列的商机：升为 SALES、分派（已有负责人的不换）、通知。 */
    private void moveToSales(Form f, OpportunityRow o, List<ListingRow> chosen, Roster roster, LocalDateTime now) {
        Long categoryId = o.categoryId() != null
                ? o.categoryId()
                : chosen.isEmpty() ? null : chosen.getFirst().categoryId();
        Assignment owner = o.ownerId() != null ? null : assigner.assign(categoryId, roster, now);
        Long ownerId = o.ownerId() != null ? o.ownerId() : owner == null ? null : Long.valueOf(owner.staffId());
        opportunities.moveToSales(o.id(), f.type().name(), ownerId, categoryId, now);
        opportunities.insertEvent(
                ids.nextId(),
                o.id(),
                "QUEUE",
                "SYSTEM",
                null,
                null,
                null,
                null,
                meta(Map.of("from", o.queue(), "to", OpportunityQueue.SALES.name())),
                null,
                now);
        assignedEvent(o.id(), owner, now);
        events.publishEvent(new OpportunityMovedToSales(
                DomainEvent.newEventId(),
                o.opportunityNo(),
                clock.instant(),
                f.type().name(),
                ownerId,
                B2bIdentity.CODE));
    }

    private void assignedEvent(long opportunityId, Assignment owner, LocalDateTime now) {
        if (owner != null) {
            opportunities.insertEvent(
                    ids.nextId(),
                    opportunityId,
                    "ASSIGNED",
                    "SYSTEM",
                    null,
                    owner.staffId(),
                    null,
                    null,
                    meta(Map.of("by", owner.by().name())),
                    null,
                    now);
        }
    }

    private String productNote(Form f, Set<String> published) {
        List<String> missing =
                f.slugs().stream().filter(s -> !published.contains(s)).toList();
        if (missing.isEmpty()) {
            return f.productNote();
        }
        String hint = messages.text(
                "B2B_MAIL.unavailableItems",
                List.of(String.join(", ", missing)),
                String.join(", ", missing),
                "zh".equals(f.language()) ? Locale.SIMPLIFIED_CHINESE : Locale.US);
        return f.productNote() == null ? hint : f.productNote() + "\n" + hint;
    }

    /** 表单与联系人资料不同的字段；新建的联系人没有差异。 */
    private String diff(Form f, ContactRow c) {
        return c == null
                ? null
                : ContactDiff.write(ContactDiff.of(
                        f.contactName(),
                        f.email(),
                        f.phone(),
                        f.company(),
                        new ContactDiff.Profile(
                                secrets.decrypt(c.nameCipher()),
                                secrets.decrypt(c.emailCipher()),
                                secrets.decrypt(c.phoneCipher()),
                                c.companyName())));
    }

    // ---------- 校验 ----------

    private Form check(SubmitInquiryCommand c) {
        if (c.requestId() == null || !REQUEST_ID.matcher(c.requestId()).matches()) {
            throw B2bFields.invalid("requestId");
        }
        if (c.source() == null) {
            throw B2bFields.invalid("source");
        }
        if (c.type() == null) {
            throw B2bFields.invalid("type");
        }
        boolean form = c.source() == InquirySource.FORM;
        boolean consent = c.source() != InquirySource.MANUAL;
        Form f = new Form(
                c.requestId(),
                c.source(),
                c.type(),
                B2bFields.line("company", c.company(), B2bFields.COMPANY, true),
                B2bFields.line("contactName", c.contactName(), B2bFields.NAME, true),
                B2bFields.email(c.email()),
                B2bFields.line("phone", c.phone(), B2bFields.PHONE, false),
                B2bFields.line("market", c.market(), B2bFields.MARKET, true),
                B2bFields.text("quantityNote", c.quantityNote(), B2bFields.QUANTITY_NOTE, false),
                B2bFields.text("message", c.message(), B2bFields.MESSAGE, form),
                B2bFields.text("productNote", c.productNote(), B2bFields.PRODUCT_NOTE, false),
                slugs(c.listingSlugs()),
                uploadTokens(c.uploadTokens()),
                B2bFields.language(c.language()),
                sourcePage(c.sourcePage()),
                utm(c.utm()),
                B2bFields.line("consentVersion", c.consentVersion(), B2bFields.CONSENT, consent),
                c.contactId(),
                c.chatSessionId(),
                null);
        return new Form(
                f.requestId(),
                f.source(),
                f.type(),
                f.company(),
                f.contactName(),
                f.email(),
                f.phone(),
                f.market(),
                f.quantityNote(),
                f.message(),
                f.productNote(),
                f.slugs(),
                f.uploadTokens(),
                f.language(),
                f.sourcePage(),
                f.utm(),
                f.consentVersion(),
                f.contactId(),
                f.chatSessionId(),
                fingerprint(f));
    }

    private String fingerprint(Form f) {
        List<Object> parts = new ArrayList<>();
        parts.add(f.source());
        parts.add(f.type());
        parts.add(f.company());
        parts.add(f.contactName());
        parts.add(f.email());
        parts.add(f.phone());
        parts.add(f.market());
        parts.add(f.quantityNote());
        parts.add(f.message());
        parts.add(f.productNote());
        if (f.source() == InquirySource.CHAT) {
            // 商品是会话带入的，随页面变，不算买家填的内容
            parts.add(f.chatSessionId());
        } else {
            parts.add(f.slugs());
        }
        parts.add(f.uploadTokens());
        return secrets.fingerprint(B2bJson.JSON.writeValueAsString(parts));
    }

    private static List<String> slugs(List<String> raw) {
        Set<String> out = new LinkedHashSet<>();
        for (String s : raw == null ? List.<String>of() : raw) {
            // 不是站点链接名的形状（不可能是商品）直接丢，不带进备注
            if (SlugRules.isValid(s)) {
                out.add(s);
            }
        }
        if ((raw != null && raw.size() > MAX_SLUGS) || out.size() > MAX_SLUGS) {
            throw B2bFields.invalid("listingSlugs");
        }
        return List.copyOf(out);
    }

    private List<String> uploadTokens(List<String> raw) {
        Set<String> out = new LinkedHashSet<>();
        for (String t : raw == null ? List.<String>of() : raw) {
            if (t == null || t.isBlank() || t.length() > 128) {
                throw new BizException(B2bError.B2B_UPLOAD_INVALID);
            }
            out.add(t.strip());
        }
        if (out.size() > settings.uploadMaxFiles()) {
            throw B2bFields.invalid("uploadTokens");
        }
        return List.copyOf(out);
    }

    /** 只留以 / 开头的路径（其余丢弃）：查询串与片段里可能有令牌或个人信息，UTM 另有字段。 */
    private static String sourcePage(String raw) {
        String path = raw == null ? "" : raw.strip().replaceFirst("(?s)[?#].*", "");
        boolean local = path.startsWith("/") && !path.startsWith("//") && !path.startsWith("/\\");
        return local ? B2bFields.line("sourcePage", path, B2bFields.SOURCE_PAGE, false) : null;
    }

    private static Map<String, String> utm(Map<String, String> raw) {
        Map<String, String> out = new TreeMap<>();
        if (raw != null) {
            raw.forEach((k, v) -> {
                if (UTM_KEYS.contains(k)) {
                    String value = B2bFields.line("utm." + k, v, B2bFields.UTM, false);
                    if (value != null) {
                        out.put(k, value);
                    }
                }
            });
        }
        return out;
    }

    private static String meta(Map<String, String> m) {
        return B2bJson.JSON.writeValueAsString(new TreeMap<>(m));
    }

    // ---------- 查询 ----------

    @Override
    public String decoyInquiryNo() {
        return numbers.inquiryNo();
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<MyInquiryRow> myInquiries(long contactId, PageQuery page) {
        List<MineRow> rows = inquiries.mine(contactId, page.size(), page.offset());
        Map<Long, List<ItemRow>> items = inquiries
                .items(rows.stream().map(MineRow::id).toList())
                .stream()
                .collect(Collectors.groupingBy(ItemRow::inquiryId));
        Map<Long, List<QuoteRow>> quotes =
                quotes(contactId, rows.stream().map(MineRow::opportunityId).collect(Collectors.toSet()));
        return PageResult.of(
                rows.stream()
                        .map(r -> {
                            boolean hasQuote = quotes.containsKey(r.opportunityId());
                            return new MyInquiryRow(
                                    r.inquiryNo(),
                                    InquiryType.valueOf(r.type()),
                                    OpportunityStatus.valueOf(r.opportunityStatus())
                                            .buyerStatus(hasQuote),
                                    r.createdAt().toInstant(ZoneOffset.UTC),
                                    items.getOrDefault(r.id(), List.of()).stream()
                                            .map(i -> B2bJson.read(i.title()))
                                            .toList(),
                                    hasQuote);
                        })
                        .toList(),
                inquiries.countMine(contactId),
                page);
    }

    @Override
    @Transactional(readOnly = true)
    public MyInquiry myInquiry(long contactId, String inquiryNo) {
        MineRow r = inquiries
                .findByNo(inquiryNo == null ? "" : inquiryNo)
                .filter(x -> x.contactId() == contactId)
                .orElseThrow(() -> new BizException(B2bError.B2B_NOT_FOUND));
        List<QuoteRow> quotes = quotes(contactId, Set.of(r.opportunityId())).getOrDefault(r.opportunityId(), List.of());
        return new MyInquiry(
                r.inquiryNo(),
                InquiryType.valueOf(r.type()),
                OpportunityStatus.valueOf(r.opportunityStatus()).buyerStatus(!quotes.isEmpty()),
                r.createdAt().toInstant(ZoneOffset.UTC),
                r.market(),
                secrets.decrypt(r.productNoteCipher()),
                secrets.decrypt(r.quantityNoteCipher()),
                secrets.decrypt(r.messageCipher()),
                inquiries.items(List.of(r.id())).stream()
                        .map(i -> new InquiryItem(i.slug(), i.refNo(), B2bJson.read(i.title())))
                        .toList(),
                attachments.ofInquiry(r.id()).stream()
                        .map(a -> new InquiryAttachment(a.id(), secrets.decrypt(a.fileNameCipher()), a.sizeBytes()))
                        .toList(),
                quotes.stream()
                        .map(q -> new MyQuote(
                                q.quoteNo(),
                                q.versionNo(),
                                Money.of(q.total(), Currency.getInstance(q.currency())),
                                q.sentAt() == null ? null : q.sentAt().toInstant(ZoneOffset.UTC),
                                q.validUntil()))
                        .toList(),
                r.chatSessionId(),
                r.submittedSignedIn());
    }

    private Map<Long, List<QuoteRow>> quotes(long contactId, Collection<Long> opportunityIds) {
        return inquiries.sentQuotes(contactId, opportunityIds).stream()
                .collect(Collectors.groupingBy(QuoteRow::opportunityId));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
