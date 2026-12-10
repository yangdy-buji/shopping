package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderProofMapper;
import com.yuanyuan.fulfillment.infrastructure.WorkOrderProofRow;
import com.yuanyuan.user.api.LegalHoldApi;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 工单凭证的删除（专题“增值服务”隐私：完工照片可能拍到住宅内部，属个人信息；变更 iteration-5 #284、#285）。凭证指除序列号以外的全部行
 * （照片、签名、确认码、定位）；序列号是商品保修信息，不含个人信息，保留。
 * <ul>
 *   <li>删除请求：买家全部已终结、未暂停的工单的凭证；进行中或被售后暂停的工单还要用（完工校验、争议），留到 2 年到期；</li>
 *   <li>到期：工单终结满 {@code fulfillment.service.proof-retention}（默认 2 年，同“售后凭证图片”留存）后删除；</li>
 *   <li>法律保留（买家或订单）一律跳过，解除后下一轮删除。</li>
 * </ul>
 * 外部存储调用不在数据库事务内：先删对象再删行，删行是单条语句；失败的行留到下次重试（幂等，对象不存在视为成功）。
 */
@Component
class ServiceProofPurge {

    private static final Logger log = LoggerFactory.getLogger(ServiceProofPurge.class);
    static final String RETENTION_KEY = "fulfillment.service.proof-retention";
    static final Duration RETENTION = Duration.ofDays(730);
    private static final int PAGE = 500;

    /** @param kept 仍在使用或法律保留，未删除；failed 对象删除失败，可重试 */
    record Result(int deleted, int kept, int failed) {}

    private final WorkOrderProofMapper proofs;
    private final ServiceWorkOrderMapper orders;
    private final ServiceProofFiles files;
    private final LegalHoldApi holds;
    private final SysConfig config;
    private final FulfillmentStore s;

    ServiceProofPurge(
            WorkOrderProofMapper proofs,
            ServiceWorkOrderMapper orders,
            ServiceProofFiles files,
            LegalHoldApi holds,
            SysConfig config,
            FulfillmentStore s) {
        this.proofs = proofs;
        this.orders = orders;
        this.files = files;
        this.holds = holds;
        this.config = config;
        this.s = s;
    }

    private List<WorkOrderProofRow> personalProofs(String workOrderNo) {
        return proofs.selectList(new QueryWrapper<WorkOrderProofRow>()
                .eq("work_order_no", workOrderNo)
                .ne("proof_type", "SERIAL_NO"));
    }

    /** 买家的凭证条数（隐私 EXPORT 回执）。 */
    int countOfBuyer(long buyerId) {
        int n = 0;
        for (ServiceWorkOrderRow w : ofBuyer(buyerId)) {
            n += personalProofs(w.workOrderNo).size();
        }
        return n;
    }

    private List<ServiceWorkOrderRow> ofBuyer(long buyerId) {
        return orders.selectList(new QueryWrapper<ServiceWorkOrderRow>().eq("buyer_id", buyerId));
    }

    Result eraseOfBuyer(long buyerId) {
        int deleted = 0;
        int kept = 0;
        int failed = 0;
        for (ServiceWorkOrderRow w : ofBuyer(buyerId)) {
            List<WorkOrderProofRow> rows = personalProofs(w.workOrderNo);
            if (rows.isEmpty()) {
                continue;
            }
            boolean inUse = !WorkOrderStore.status(w).terminal() || w.holdBizNo != null;
            if (inUse || holds.isHeld(LegalHoldApi.SCOPE_ORDER, w.orderNo)) {
                kept += rows.size();
                continue;
            }
            for (WorkOrderProofRow p : rows) {
                if (deleteOne(p)) {
                    deleted++;
                } else {
                    failed++;
                }
            }
        }
        return new Result(deleted, kept, failed);
    }

    /** 到期删除（按 id 翻页，跳过的行不挡后面的）。 */
    Result purgeExpired() {
        Duration retention = config.getDuration(RETENTION_KEY, RETENTION);
        LocalDateTime cutoff = LocalDateTime.ofInstant(s.now().minus(retention), ZoneOffset.UTC);
        int deleted = 0;
        int kept = 0;
        int failed = 0;
        long afterId = 0;
        while (true) {
            List<WorkOrderProofRow> page = proofs.expired(cutoff, afterId, PAGE);
            for (WorkOrderProofRow p : page) {
                afterId = p.id;
                ServiceWorkOrderRow w =
                        orders.selectOne(new QueryWrapper<ServiceWorkOrderRow>().eq("work_order_no", p.workOrderNo));
                if (w == null || isHeld(w)) {
                    kept++;
                } else if (deleteOne(p)) {
                    deleted++;
                } else {
                    failed++;
                }
            }
            if (page.size() < PAGE) {
                break;
            }
        }
        if (deleted + failed > 0) {
            log.info("service proof retention: deleted={}, kept={}, failed={}", deleted, kept, failed);
        }
        return new Result(deleted, kept, failed);
    }

    private boolean isHeld(ServiceWorkOrderRow w) {
        return holds.isHeld(LegalHoldApi.SCOPE_USER, String.valueOf(w.buyerId))
                || holds.isHeld(LegalHoldApi.SCOPE_ORDER, w.orderNo);
    }

    private boolean deleteOne(WorkOrderProofRow p) {
        try {
            files.delete(p.fileKey);
        } catch (RuntimeException e) {
            log.warn(
                    "service proof object delete failed: proof={}, cause={}",
                    p.id,
                    e.getClass().getSimpleName());
            return false;
        }
        proofs.deleteById(p.id);
        return true;
    }
}
