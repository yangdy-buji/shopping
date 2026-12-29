package com.yuanyuan.invoice.application;

import com.yuanyuan.channel.tax.api.InvoiceChannelApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.events.invoice.InvoiceIssued;
import com.yuanyuan.events.invoice.InvoiceReversed;
import com.yuanyuan.invoice.api.InvoiceAdminApi;
import com.yuanyuan.invoice.api.InvoiceBuyerApi;
import com.yuanyuan.invoice.api.InvoiceError;
import com.yuanyuan.invoice.api.InvoiceStatus;
import com.yuanyuan.invoice.api.InvoiceTitleInput;
import com.yuanyuan.invoice.api.InvoiceView;
import com.yuanyuan.invoice.api.SellerInvoiceApi;
import com.yuanyuan.invoice.api.SellerInvoiceApi.SellerInvoiceView;
import com.yuanyuan.invoice.domain.InvoicePlan;
import com.yuanyuan.invoice.infrastructure.InvoiceRecordMapper;
import com.yuanyuan.invoice.infrastructure.InvoiceRecordRow;
import com.yuanyuan.invoice.infrastructure.InvoiceRequestMapper;
import com.yuanyuan.invoice.infrastructure.InvoiceRequestRow;
import com.yuanyuan.trade.api.InvoiceSourceApi;
import com.yuanyuan.trade.api.OrderStatus;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 开票申请与对账推进（中国站 C3-4c，变更 cn-#39）。
 *
 * <p>{@link #reconcile} 在申请行锁内比较“有效蓝票”与“当前应开”，决定开蓝票、红冲、无需开票或等待；只写状态与记录，不调服务商——提交与查询由
 * {@link InvoiceProcessor} 在事务外进行。同一申请同时最多一张在途记录（current_record_no），在途记录结束后再对账一次，退款与改抬头不会丢。
 */
@Service
class InvoiceService implements InvoiceBuyerApi, InvoiceAdminApi, SellerInvoiceApi {

    private static final Logger log = LoggerFactory.getLogger(InvoiceService.class);
    static final JsonMapper JSON = JsonMapper.builder().build();

    static final String SELLER_TODO = "SELLER_TODO";
    private static final String VOID = "VOID";
    /** 买家页面打开后可能过一阵才点下载。 */
    private static final Duration FILE_TTL = Duration.ofHours(1);

    private final InvoiceRequestMapper requests;
    private final InvoiceRecordMapper records;
    private final InvoiceSourceApi trade;
    private final InvoiceChannelApi channel;
    private final InvoiceSettings settings;
    private final ApplicationEventPublisher events;
    private final Clock clock;
    private final IdGenerator ids;
    private final ObjectProvider<ObjectStorage> storage;

    InvoiceService(
            InvoiceRequestMapper requests,
            InvoiceRecordMapper records,
            InvoiceSourceApi trade,
            InvoiceChannelApi channel,
            InvoiceSettings settings,
            ApplicationEventPublisher events,
            Clock clock,
            IdGenerator ids,
            ObjectProvider<ObjectStorage> storage) {
        this.requests = requests;
        this.records = records;
        this.trade = trade;
        this.channel = channel;
        this.settings = settings;
        this.events = events;
        this.clock = clock;
        this.ids = ids;
        this.storage = storage;
    }

    // ---------------------------------------------------------------- 买家

    @Override
    public boolean enabled() {
        return settings.enabled();
    }

    @Override
    @Transactional
    public InvoiceView apply(long userId, String orderNo, InvoiceTitleInput title) {
        requireEnabled();
        InvoiceSourceApi.InvoiceSource src = ownedSource(userId, orderNo);
        if (src.status() == OrderStatus.WAIT_PAY || src.status() == OrderStatus.CLOSED) {
            throw new BizException(InvoiceError.INVOICE_ORDER_NOT_ELIGIBLE);
        }
        InvoiceTitles.Normalized t = InvoiceTitles.normalize(title);
        LocalDateTime now = now();
        // 先普通读：不存在时不对空行加锁（避免间隙锁与并发首次申请互锁），插入撞唯一键再按已存在处理
        InvoiceRequestRow r = requests.findByOrder(orderNo) == null ? null : requests.lockByOrder(orderNo);
        if (r == null) {
            r = new InvoiceRequestRow();
            r.orderNo = src.orderNo();
            r.parentOrderNo = src.parentOrderNo();
            r.userId = src.userId();
            r.bizCode = src.bizCode();
            r.sellerId = src.sellerIssues() ? src.sellerId() : null;
            fill(r, t);
            r.status = InvoiceStatus.PENDING.name();
            r.createdAt = now;
            r.updatedAt = now;
            try {
                requests.insert(r);
            } catch (DuplicateKeyException e) {
                // 并发首次申请：另一请求已插入，按修改抬头处理
                r = requests.lockByOrder(orderNo);
                changeTitle(r, t, now);
            }
        } else {
            changeTitle(r, t, now);
        }
        reconcileLocked(requests.lockByOrder(orderNo));
        return view(requests.findByOrder(orderNo), false);
    }

    private void changeTitle(InvoiceRequestRow r, InvoiceTitles.Normalized t, LocalDateTime now) {
        InvoiceStatus st = InvoiceStatus.valueOf(r.status);
        // 商家还没开票时可以改抬头：随后的对账会换一条新的待开记录
        boolean busy = st == InvoiceStatus.ISSUING && sellerTodo(r) == null;
        if (busy || st == InvoiceStatus.RED_MANUAL || pendingAtProvider(r)) {
            throw new BizException(InvoiceError.INVOICE_BUSY);
        }
        if (InvoiceTitles.same(r, t)) {
            return;
        }
        boolean issued = records.activeBlue(r.id) != null;
        if (issued && r.titleChanges >= 1) {
            throw new BizException(InvoiceError.INVOICE_TITLE_CHANGE_LIMIT);
        }
        fill(r, t);
        r.titleChanges = issued ? r.titleChanges + 1 : r.titleChanges;
        r.updatedAt = now;
        if (requests.updateTitle(r) == 0) {
            throw new IllegalStateException("invoice request changed concurrently: " + r.orderNo);
        }
        if (st == InvoiceStatus.FAILED || st == InvoiceStatus.CANCELED) {
            // 改了抬头即重新对账（失败原因若是抬头被服务商拒绝，改后自动重提）
            transitionOrFail(r.id, r.version + 1, r.orderNo, InvoiceStatus.PENDING.name(), null, null, now);
        }
    }

    private static void fill(InvoiceRequestRow r, InvoiceTitles.Normalized t) {
        r.special = t.special();
        r.titleType = t.company() ? "COMPANY" : "PERSONAL";
        r.titleName = t.name();
        r.taxNo = t.taxNo();
        r.address = t.address();
        r.phone = t.phone();
        r.bankName = t.bankName();
        r.bankAccount = t.bankAccount();
        r.mobile = t.mobile();
        r.email = t.email();
    }

    @Override
    public InvoiceView get(long userId, String orderNo) {
        requireEnabled();
        InvoiceRequestRow r = requests.findByOrder(orderNo);
        if (r == null || r.userId != userId) {
            throw new BizException(InvoiceError.INVOICE_NOT_FOUND);
        }
        return view(r, false);
    }

    @Override
    public List<InvoiceView> list(long userId, int limit) {
        requireEnabled();
        return requests.listByUser(userId, Math.clamp(limit, 1, 100)).stream()
                .map(r -> view(r, false))
                .toList();
    }

    // ---------------------------------------------------------------- 后台

    @Override
    public List<InvoiceView> list(InvoiceStatus status, String orderNo, int limit) {
        String no = orderNo == null || orderNo.isBlank() ? null : orderNo.strip();
        return requests.list(status == null ? null : status.name(), no, Math.clamp(limit, 1, 200)).stream()
                .map(r -> view(r, true))
                .toList();
    }

    @Override
    public InvoiceView get(String orderNo) {
        InvoiceRequestRow r = requests.findByOrder(orderNo);
        if (r == null) {
            throw new BizException(InvoiceError.INVOICE_NOT_FOUND);
        }
        return view(r, true);
    }

    @Override
    @Transactional
    public InvoiceView retry(String orderNo, long operatorId) {
        InvoiceRequestRow r = requests.lockByOrder(orderNo);
        if (r == null) {
            throw new BizException(InvoiceError.INVOICE_NOT_FOUND);
        }
        if (!InvoiceStatus.FAILED.name().equals(r.status)) {
            throw new BizException(InvoiceError.INVOICE_NOT_RETRYABLE);
        }
        LocalDateTime now = now();
        InvoiceRecordRow rec = r.currentRecordNo == null ? null : records.find(r.currentRecordNo);
        if (rec != null && "FAILED".equals(rec.status) && InvoiceProcessor.ambiguous(rec.reasonCode)) {
            // 结果不明（查询超时、提交重试用完）：服务商可能已受理，继续用原请求号（服务商按请求号幂等），不换号重开
            boolean timeout = InvoiceProcessor.TIMEOUT.equals(rec.reasonCode);
            rec.status = timeout ? "PROCESSING" : "SUBMITTING";
            rec.polls = 0;
            rec.attempts = timeout ? rec.attempts : 0;
            rec.nextRetryAt = now;
            rec.updatedAt = now;
            if (records.update(rec) == 0) {
                throw new IllegalStateException("invoice record changed concurrently: " + rec.recordNo);
            }
            transitionOrFail(r.id, r.version, r.orderNo, InvoiceStatus.ISSUING.name(), rec.recordNo, null, now);
        } else {
            transitionOrFail(r.id, r.version, r.orderNo, InvoiceStatus.PENDING.name(), null, null, now);
            reconcileLocked(requests.lockByOrder(orderNo));
        }
        log.info("invoice retried: order={}, operator={}", orderNo, operatorId);
        return view(requests.findByOrder(orderNo), true);
    }

    @Override
    @Transactional
    public InvoiceView confirmManualRed(String recordNo, String redInvoiceNo, long operatorId) {
        String no = invoiceNo(redInvoiceNo, InvoiceError.INVOICE_RED_NO_INVALID);
        InvoiceRecordRow red = records.find(recordNo);
        if (red == null) {
            throw new BizException(InvoiceError.INVOICE_NOT_FOUND);
        }
        InvoiceRequestRow r = requests.lockByOrder(red.orderNo);
        red = records.find(recordNo);
        if (red.blue() || !"RED_MANUAL".equals(red.status)) {
            throw new BizException(InvoiceError.INVOICE_NOT_MANUAL_RED);
        }
        LocalDateTime now = now();
        red.status = "ISSUED";
        red.invoiceNo = no;
        red.issuedAt = now;
        red.operatorId = operatorId;
        red.nextRetryAt = null;
        red.updatedAt = now;
        if (records.update(red) == 0) {
            throw new IllegalStateException("invoice record changed concurrently: " + recordNo);
        }
        redIssued(r, red, true, now);
        log.info("invoice manual red confirmed: record={}, operator={}", recordNo, operatorId);
        return view(requests.findByOrder(red.orderNo), true);
    }

    // ---------------------------------------------------------------- 商家开票（#1073）

    @Override
    public PageResult<SellerInvoiceView> list(long sellerId, boolean todo, String orderNo, PageQuery page) {
        requireEnabled();
        String no = orderNo == null || orderNo.isBlank() ? null : orderNo.strip();
        return PageResult.of(
                requests.listBySeller(sellerId, todo, no, page.size(), page.offset()).stream()
                        .map(this::sellerView)
                        .toList(),
                requests.countBySeller(sellerId, todo, no),
                page);
    }

    @Override
    @Transactional
    public SellerInvoiceView issue(long sellerId, String recordNo, String invoiceNo, String fileKey, long staffId) {
        String no = invoiceNo(invoiceNo, InvoiceError.INVOICE_NO_INVALID);
        ObjectStorage st = storage.getIfAvailable();
        String prefix = SellerInvoiceApi.filePrefix(sellerId);
        if (fileKey == null
                || !fileKey.startsWith(prefix)
                || !fileKey.substring(prefix.length()).matches("[0-9a-f]{32}\\.pdf")
                || st == null
                || !st.exists(fileKey)) {
            throw new BizException(InvoiceError.INVOICE_FILE_INVALID);
        }
        InvoiceRequestRow r = lockSellerRequest(sellerId, recordNo);
        InvoiceRecordRow rec = records.find(recordNo);
        boolean first = SELLER_TODO.equals(rec.status);
        // 已开具的可以更正传错的文件或号码
        if (!rec.blue() || (!first && !"ISSUED".equals(rec.status))) {
            throw new BizException(InvoiceError.INVOICE_SELLER_TASK_CHANGED);
        }
        LocalDateTime now = now();
        rec.status = "ISSUED";
        rec.invoiceNo = no;
        rec.pdfUrl = fileKey;
        rec.issuedAt = first ? now : rec.issuedAt;
        rec.operatorId = staffId;
        rec.updatedAt = now;
        updateOrFail(rec);
        if (first) {
            blueIssued(r, rec, now);
        }
        return sellerView(requests.findByOrder(r.orderNo));
    }

    @Override
    @Transactional
    public SellerInvoiceView confirmRed(long sellerId, String recordNo, String redInvoiceNo, long staffId) {
        lockSellerRequest(sellerId, recordNo);
        confirmManualRed(recordNo, redInvoiceNo, staffId);
        return sellerView(requests.findByOrder(records.find(recordNo).orderNo));
    }

    /** 别的商家的记录按不存在处理。 */
    private InvoiceRequestRow lockSellerRequest(long sellerId, String recordNo) {
        requireEnabled();
        InvoiceRecordRow rec = records.find(recordNo);
        InvoiceRequestRow r = rec == null ? null : requests.lockByOrder(rec.orderNo);
        if (r == null || !Objects.equals(r.sellerId, sellerId)) {
            throw new BizException(InvoiceError.INVOICE_NOT_FOUND);
        }
        return r;
    }

    private static String invoiceNo(String raw, InvoiceError error) {
        String no = raw == null ? "" : raw.strip();
        if (!no.matches("[0-9A-Za-z]{8,32}")) {
            throw new BizException(error);
        }
        return no;
    }

    private void updateOrFail(InvoiceRecordRow rec) {
        if (records.update(rec) == 0) {
            throw new IllegalStateException("invoice record changed concurrently: " + rec.recordNo);
        }
    }

    /** 等商家开票的记录；没有为空。 */
    private InvoiceRecordRow sellerTodo(InvoiceRequestRow r) {
        if (r.sellerId == null || r.currentRecordNo == null) {
            return null;
        }
        InvoiceRecordRow rec = records.find(r.currentRecordNo);
        return rec != null && SELLER_TODO.equals(rec.status) ? rec : null;
    }

    private SellerInvoiceView sellerView(InvoiceRequestRow r) {
        List<InvoiceRecordRow> all = records.byRequest(r.id);
        InvoiceRecordRow task = all.stream()
                .filter(x -> SELLER_TODO.equals(x.status) || "RED_MANUAL".equals(x.status))
                .findFirst()
                .orElse(null);
        InvoiceRecordRow blue = all.stream()
                .filter(x -> x.blue() && "ISSUED".equals(x.status))
                .findFirst()
                .orElse(null);
        List<InvoicePlan.Line> lines = task == null || !task.blue()
                ? List.of()
                : JSON.readValue(task.linesJson, new TypeReference<List<InvoicePlan.Line>>() {});
        return new SellerInvoiceView(
                r.orderNo,
                InvoiceStatus.valueOf(r.status),
                new SellerInvoiceApi.SellerInvoiceTitle(
                        r.company(),
                        Boolean.TRUE.equals(r.special),
                        r.titleName,
                        r.taxNo,
                        r.address,
                        r.phone,
                        r.bankName,
                        r.bankAccount,
                        r.email),
                task == null
                        ? null
                        : new SellerInvoiceApi.SellerInvoiceTask(
                                task.recordNo,
                                !task.blue(),
                                money(task.amount, task.currency),
                                lines.stream()
                                        .map(l -> new SellerInvoiceApi.SellerInvoiceLine(
                                                l.name(), l.quantity(), money(l.amount(), task.currency)))
                                        .toList()),
                blue == null
                        ? null
                        : new SellerInvoiceApi.IssuedSellerInvoice(
                                blue.recordNo,
                                blue.invoiceNo,
                                money(blue.amount, blue.currency),
                                fileUrl(blue.pdfUrl),
                                instant(blue.issuedAt)),
                instant(r.createdAt));
    }

    private static Money money(BigDecimal amount, String currency) {
        return Money.of(amount, java.util.Currency.getInstance(currency));
    }

    /** 商家上传的发票存的是对象存储键，看的时候换成限时地址；服务商的本来就是地址。 */
    private String fileUrl(String pdf) {
        if (pdf == null || !pdf.startsWith(SellerInvoiceApi.FILE_ROOT)) {
            return pdf;
        }
        ObjectStorage st = storage.getIfAvailable();
        return st == null ? null : st.presignGet(pdf, FILE_TTL).url();
    }

    // ---------------------------------------------------------------- 对账

    /** 子单完成、退款、在途记录结束后调用；没有申请时什么也不做。须在事务里。 */
    @Transactional
    public void reconcile(String orderNo) {
        if (requests.findByOrder(orderNo) == null) {
            // 绝大多数子单没有开票申请：不对不存在的行加锁
            return;
        }
        InvoiceRequestRow r = requests.lockByOrder(orderNo);
        if (r != null) {
            reconcileLocked(r);
        }
    }

    /** 已持有申请行锁。 */
    void reconcileLocked(InvoiceRequestRow r) {
        InvoiceStatus st = InvoiceStatus.valueOf(r.status);
        InvoiceRecordRow todo = st == InvoiceStatus.ISSUING ? sellerTodo(r) : null;
        if ((st == InvoiceStatus.ISSUING && todo == null)
                || st == InvoiceStatus.RED_MANUAL
                || st == InvoiceStatus.FAILED) {
            // 在途记录结束、运营回填或重试后会再对账
            return;
        }
        InvoiceSourceApi.InvoiceSource src = trade.source(r.orderNo);
        boolean bySeller = r.sellerId != null;
        List<InvoicePlan.SourceLine> lines = src.lines().stream()
                .map(l -> new InvoicePlan.SourceLine(
                        l.title(),
                        l.taxCode(),
                        l.quantity(),
                        l.remainingQuantity(),
                        l.net().amount(),
                        l.taxRate()))
                .toList();
        InvoicePlan.Target target = bySeller
                ? InvoicePlan.sellerTarget(lines, src.freightNet().amount())
                : InvoicePlan.target(lines, src.freightNet().amount(), src.freightTaxRate(), settings.freightTaxCode());
        InvoiceRecordRow blue = records.activeBlue(r.id);
        InvoicePlan.Decision d = InvoicePlan.decide(
                src.status() == OrderStatus.COMPLETED,
                src.status() == OrderStatus.CLOSED,
                blue == null ? null : new InvoicePlan.ActiveBlue(blue.amount, blue.titleRev),
                r.titleRev,
                target);
        LocalDateTime now = now();
        if (todo != null) {
            if (d.step() == InvoicePlan.Step.ISSUE
                    && todo.amount.compareTo(target.total()) == 0
                    && todo.titleRev.equals(r.titleRev)) {
                return;
            }
            // 商家开票前又退了款或改了抬头：旧的作废，按最新内容重来
            todo.status = VOID;
            todo.updatedAt = now;
            updateOrFail(todo);
        }
        switch (d.step()) {
            case WAIT -> moveTo(r, InvoiceStatus.PENDING, null, null, now);
            case MATCHED -> moveTo(r, InvoiceStatus.ISSUED, null, null, now);
            case CANCEL -> moveTo(r, InvoiceStatus.CANCELED, null, null, now);
            case FAIL -> {
                log.warn("invoice cannot be issued: order={}, reason={}", r.orderNo, d.reason());
                moveTo(r, InvoiceStatus.FAILED, null, d.reason(), now);
            }
            case ISSUE -> {
                InvoiceRecordRow rec = newRecord(r, "BLUE", now);
                rec.amount = target.total();
                rec.taxAmount = target.totalTax();
                rec.linesJson = JSON.writeValueAsString(target.lines());
                rec.titleRev = r.titleRev;
                rec.status = bySeller ? SELLER_TODO : "SUBMITTING";
                rec.nextRetryAt = bySeller ? null : now;
                records.insert(rec);
                moveTo(r, InvoiceStatus.ISSUING, rec.recordNo, null, now);
            }
            case RED -> {
                InvoiceRecordRow rec = newRecord(r, "RED", now);
                rec.originalRecordNo = blue.recordNo;
                rec.redOf = blue.recordNo;
                rec.redReason = d.reason();
                rec.special = blue.special;
                rec.titleRev = blue.titleRev;
                rec.amount = blue.amount;
                rec.taxAmount = blue.taxAmount;
                boolean auto = !bySeller && channel.redSupported();
                rec.status = auto ? "SUBMITTING" : "RED_MANUAL";
                rec.nextRetryAt = auto ? now : null;
                records.insert(rec);
                moveTo(r, auto ? InvoiceStatus.ISSUING : InvoiceStatus.RED_MANUAL, rec.recordNo, null, now);
                if (!auto) {
                    log.warn("invoice red needs manual reversal: order={}, blue={}", r.orderNo, blue.recordNo);
                }
            }
        }
    }

    private InvoiceRecordRow newRecord(InvoiceRequestRow r, String type, LocalDateTime now) {
        InvoiceRecordRow rec = new InvoiceRecordRow();
        // 服务商要求请求号对销方税号永久唯一：用雪花 id（含时间），库重建、多环境共用沙箱税号也不会撞号
        rec.recordNo = (type.equals("BLUE") ? "IVB" : "IVR") + ids.nextId();
        rec.requestId = r.id;
        rec.orderNo = r.orderNo;
        rec.type = type;
        rec.special = r.special;
        rec.currency = SiteContext.currencyCode();
        rec.createdAt = now;
        rec.updatedAt = now;
        return rec;
    }

    /**
     * 条件更新申请状态（WHERE version）；影响 0 行 = 申请被并发改动，抛错回滚，不让申请与开票记录的状态脱节
     * （原先有 4 处不看返回值，全局 review 2026-12-19 C-06）。
     */
    void transitionOrFail(
            long id,
            int version,
            String orderNo,
            String to,
            String currentRecordNo,
            String failReason,
            LocalDateTime now) {
        if (requests.transition(id, version, to, currentRecordNo, failReason, now) == 0) {
            throw new IllegalStateException("invoice request changed concurrently: " + orderNo);
        }
    }

    private void moveTo(
            InvoiceRequestRow r, InvoiceStatus to, String currentRecordNo, String failReason, LocalDateTime now) {
        if (to.name().equals(r.status)
                && Objects.equals(currentRecordNo, r.currentRecordNo)
                && Objects.equals(failReason, r.failReason)) {
            return;
        }
        if (requests.transition(r.id, r.version, to.name(), currentRecordNo, failReason, now) == 0) {
            throw new IllegalStateException("invoice request changed concurrently: " + r.orderNo);
        }
        r.version = r.version + 1;
        r.status = to.name();
        r.currentRecordNo = currentRecordNo;
        r.failReason = failReason;
    }

    // ---------------------------------------------------------------- 记录结束（InvoiceProcessor 在申请行锁内调用）

    /** 蓝票开具：发事件，清在途，再对账（开具期间可能有退款或改抬头）。 */
    void blueIssued(InvoiceRequestRow r, InvoiceRecordRow blue, LocalDateTime now) {
        publish(new InvoiceIssued(
                DomainEvent.newEventId(),
                blue.recordNo,
                clock.instant(),
                r.orderNo,
                r.userId,
                blue.invoiceNo,
                blue.amount,
                blue.taxAmount,
                blue.currency,
                Boolean.TRUE.equals(blue.special),
                instant(blue.issuedAt),
                r.bizCode));
        moveTo(r, InvoiceStatus.PENDING, null, null, now);
        reconcileLocked(r);
    }

    /** 红票开具（服务商或人工回填）：原蓝票记 REVERSED，发事件，清在途，按剩余金额再对账。 */
    void redIssued(InvoiceRequestRow r, InvoiceRecordRow red, boolean manual, LocalDateTime now) {
        InvoiceRecordRow blue = records.find(red.originalRecordNo);
        blue.status = "REVERSED";
        blue.updatedAt = now;
        if (records.update(blue) == 0) {
            throw new IllegalStateException("invoice blue changed concurrently: " + blue.recordNo);
        }
        publish(new InvoiceReversed(
                DomainEvent.newEventId(),
                red.recordNo,
                clock.instant(),
                r.orderNo,
                r.userId,
                blue.invoiceNo,
                red.invoiceNo,
                red.redReason,
                manual,
                r.bizCode));
        moveTo(r, InvoiceStatus.PENDING, null, null, now);
        reconcileLocked(r);
    }

    /** 记录失败：申请转 FAILED 等运营处理（current_record_no 保留指向失败记录）。 */
    void recordFailed(InvoiceRequestRow r, InvoiceRecordRow rec, LocalDateTime now) {
        moveTo(r, InvoiceStatus.FAILED, rec.recordNo, rec.reasonCode, now);
    }

    private void publish(DomainEvent e) {
        events.publishEvent(e);
    }

    // ---------------------------------------------------------------- 视图

    private InvoiceView view(InvoiceRequestRow r, boolean admin) {
        List<InvoiceView.RecordView> recs = records.byRequest(r.id).stream()
                .filter(x -> admin || "ISSUED".equals(x.status) || "REVERSED".equals(x.status))
                .map(x -> new InvoiceView.RecordView(
                        x.recordNo,
                        x.type,
                        x.originalRecordNo,
                        x.redReason,
                        x.status,
                        Money.of(x.amount, java.util.Currency.getInstance(x.currency)),
                        Money.of(x.taxAmount, java.util.Currency.getInstance(x.currency)),
                        x.invoiceNo,
                        instant(x.issuedAt),
                        fileUrl(x.pdfUrl),
                        x.ofdUrl,
                        admin ? x.reasonCode : null,
                        admin ? x.attempts : 0,
                        admin ? instant(x.nextRetryAt) : null))
                .toList();
        return new InvoiceView(
                r.orderNo,
                r.parentOrderNo,
                InvoiceStatus.valueOf(r.status),
                r.company(),
                Boolean.TRUE.equals(r.special),
                admin ? InvoiceTitles.maskName(r.titleName) : r.titleName,
                admin ? InvoiceTitles.maskTaxNo(r.taxNo) : r.taxNo,
                r.titleChanges,
                admin ? r.failReason : null,
                instant(r.createdAt),
                recs,
                r.sellerId == null ? "" : String.valueOf(r.sellerId));
    }

    // ---------------------------------------------------------------- 工具

    /** FAILED 且最后一张记录结果不明：服务商可能已受理，不能换号重开（只能后台重试原请求号）。 */
    private boolean pendingAtProvider(InvoiceRequestRow r) {
        if (!InvoiceStatus.FAILED.name().equals(r.status) || r.currentRecordNo == null) {
            return false;
        }
        InvoiceRecordRow rec = records.find(r.currentRecordNo);
        return rec != null && "FAILED".equals(rec.status) && InvoiceProcessor.ambiguous(rec.reasonCode);
    }

    private void requireEnabled() {
        if (!settings.enabled()) {
            throw new BizException(InvoiceError.INVOICE_DISABLED);
        }
    }

    private InvoiceSourceApi.InvoiceSource ownedSource(long userId, String orderNo) {
        InvoiceSourceApi.InvoiceSource src;
        try {
            src = trade.source(orderNo);
        } catch (BizException e) {
            throw new BizException(InvoiceError.INVOICE_ORDER_NOT_FOUND);
        }
        if (src.userId() != userId) {
            throw new BizException(InvoiceError.INVOICE_ORDER_NOT_FOUND);
        }
        return src;
    }

    LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }
}
