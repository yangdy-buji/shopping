package com.yuanyuan.supply.application;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.supply.infrastructure.ExceptionRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 开异常工单（在调用方事务里）。同一类型 + 对象只有一张未结工单。SLA：资金与取消拦截 4 小时，其余 24 小时。
 * 工单的列表、认领与处理（重试、换源、关闭）见 {@code SupplyExceptionApi}。
 */
@Component
public class SupplyExceptions {

    private static final Logger log = LoggerFactory.getLogger(SupplyExceptions.class);

    /** 工单类型。 */
    public static final String NEEDS_ACTION = "NEEDS_ACTION";

    public static final String UNKNOWN_OUTCOME = "UNKNOWN_OUTCOME";
    public static final String INVALID_REQUEST = "INVALID_REQUEST";
    public static final String PRICE_ABOVE_MAX = "PRICE_ABOVE_MAX";
    public static final String AWAITING_FUNDS = "AWAITING_FUNDS";
    public static final String PAYMENT_FAILED = "PAYMENT_FAILED";
    /** 已付款，供应商却拒单、拦截（业务拒绝）或账号停用：不自动换源，核对受理或退款（iteration-5 #1043）。 */
    public static final String PAID_NOT_ACCEPTED = "PAID_NOT_ACCEPTED";

    public static final String CANCEL_INTERCEPT = "CANCEL_INTERCEPT";
    public static final String CARRIER_UNMAPPED = "CARRIER_UNMAPPED";
    public static final String CONNECTION_AUTH = "CONNECTION_AUTH";
    public static final String ACCOUNT_SUSPENDED = "ACCOUNT_SUSPENDED";
    public static final String UNRECOGNIZED_EVENT = "UNRECOGNIZED_EVENT";
    public static final String INBOX_FAILED = "INBOX_FAILED";
    public static final String SUPPLIER_CANCELLED = "SUPPLIER_CANCELLED";
    public static final String SLA_NOT_ACCEPTED = "SLA_NOT_ACCEPTED";
    public static final String SLA_NOT_SHIPPED = "SLA_NOT_SHIPPED";
    public static final String NO_SOURCE = "NO_SOURCE";
    // ---- 平台 SPI S9（platform-spi #905–#908） ----
    /** 草稿索赔距提交截止不足 5 天。 */
    public static final String CLAIM_DEADLINE = "CLAIM_DEADLINE";
    /** 供应商驳回索赔（运营决定是否申诉）。 */
    public static final String CLAIM_REJECTED = "CLAIM_REJECTED";
    /** 余额流水对账差异次日复核仍不平。 */
    public static final String RECON_DIFF = "RECON_DIFF";
    /** 余额低于水位（恢复后自动关闭）。 */
    public static final String WALLET_LOW = "WALLET_LOW";
    /** 长期没有采购扣款（供应商账号可能被停用）。 */
    public static final String WALLET_IDLE = "WALLET_IDLE";

    /** 对象类型。 */
    public static final String REF_PO = "PO";

    public static final String REF_INBOX = "INBOX";
    public static final String REF_CONNECTION = "CONNECTION";
    public static final String REF_SHIPMENT = "SHIPMENT";
    public static final String REF_CANCEL = "CANCEL";
    /** 索赔（ref_id = 索赔单号）；S6 的 CLAIM_PENDING 也用它。 */
    public static final String REF_CLAIM = "CLAIM";
    /** 对账差异（ref_id = 差异 id）。 */
    public static final String REF_RECON_DIFF = "RECON_DIFF";

    private static final Map<String, Duration> SLA = Map.of(
            AWAITING_FUNDS, Duration.ofHours(4),
            PAID_NOT_ACCEPTED, Duration.ofHours(4),
            CANCEL_INTERCEPT, Duration.ofHours(4),
            ACCOUNT_SUSPENDED, Duration.ofHours(1),
            CONNECTION_AUTH, Duration.ofHours(1));

    private final ExceptionRepository repo;
    private final IdGenerator ids;
    private final Clock clock;

    public SupplyExceptions(ExceptionRepository repo, IdGenerator ids, Clock clock) {
        this.repo = repo;
        this.ids = ids;
        this.clock = clock;
    }

    /** @return 是否新开（已有未结的同类工单时为 false） */
    public boolean open(long supplierId, String type, String refType, String refId, String reasonCode, String detail) {
        Instant now = clock.instant();
        boolean opened = repo.open(
                ids.nextId(),
                supplierId,
                type,
                refType,
                refId,
                reasonCode,
                detail,
                now.plus(SLA.getOrDefault(type, Duration.ofHours(24))),
                now);
        if (opened) {
            log.warn("supply exception opened: type={} ref={}:{} reason={}", type, refType, refId, reasonCode);
        }
        return opened;
    }

    /** 关闭某对象的未结同类工单（条件已恢复，如余额回到水位以上）；返回关闭的张数。 */
    public int closeOpen(String type, String refType, String refId, String note) {
        int n = 0;
        for (var r : repo.findOpen(type, refType, refId)) {
            n += repo.resolve(r.id(), r.version(), "AUTO_CLOSED", note, null, clock.instant());
        }
        if (n > 0) {
            log.info("supply exception auto-closed: type={} ref={}:{}", type, refType, refId);
        }
        return n;
    }

    public long countOpen(String type) {
        return repo.countOpen(type);
    }

    /** 某对象是否开过某类工单（含已处理），用于“同一对象只开一次”的提醒。 */
    public boolean everOpened(String type, String refType, String refId) {
        return repo.byRef(refType, refId).stream().anyMatch(r -> r.type().equals(type));
    }
}
