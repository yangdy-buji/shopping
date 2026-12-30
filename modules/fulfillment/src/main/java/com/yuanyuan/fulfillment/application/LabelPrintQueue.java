package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.LabelPrintApi;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** 见 {@link LabelPrintApi}。领取用条件更新，两台电脑同时来也只有一台领到。 */
@Service
class LabelPrintQueue implements LabelPrintApi {

    private static final Logger log = LoggerFactory.getLogger(LabelPrintQueue.class);
    /** 只自动打刚打单的：助手停了几天再开，不把旧面单一次全打出来。 */
    static final Duration WINDOW = Duration.ofHours(24);

    static final Duration LEASE = Duration.ofMinutes(5);
    static final int MAX_ATTEMPTS = 3;
    private static final int CANDIDATES = 10;

    private final FulfillmentStore s;
    private final LabelFiles files;

    LabelPrintQueue(FulfillmentStore s, LabelFiles files) {
        this.s = s;
        this.files = files;
    }

    @Override
    public Optional<PrintJob> claimNext(long sellerId) {
        LocalDateTime leaseExpired = s.ldt(s.now().minus(LEASE));
        List<PackageRow> waiting = s.packages.selectList(new QueryWrapper<PackageRow>()
                .eq("status", PackageStatus.LABELED.name())
                .gt("labeled_at", s.ldt(s.now().minus(WINDOW)))
                .eq("seller_id", sellerId)
                .eq("direction", Direction.OUTBOUND.name())
                .eq("label_format", "PDF")
                .isNull("printed_at")
                .lt("print_attempts", MAX_ATTEMPTS)
                .and(w -> w.isNull("print_claimed_at").or().lt("print_claimed_at", leaseExpired))
                .orderByAsc("labeled_at")
                .last("LIMIT %d".formatted(CANDIDATES)));
        for (PackageRow p : waiting) {
            int claimed = s.packages.update(
                    null,
                    new UpdateWrapper<PackageRow>()
                            .set("print_claimed_at", s.nowLdt())
                            .setSql("print_attempts = print_attempts + 1")
                            .eq("package_no", p.packageNo)
                            .eq("status", PackageStatus.LABELED.name())
                            .eq("print_attempts", p.printAttempts)
                            .isNull("printed_at"));
            if (claimed == 1) {
                return Optional.of(new PrintJob(p.packageNo, p.bizNo));
            }
        }
        return Optional.empty();
    }

    @Override
    public byte[] label(long sellerId, String packageNo) {
        PackageRow p = owned(sellerId, packageNo);
        if (!PackageStatus.LABELED.name().equals(p.status) || p.printClaimedAt == null) {
            throw new BizException(FulfillmentError.FUL_PACKAGE_NOT_FOUND);
        }
        return files.load(p);
    }

    @Override
    public void printed(long sellerId, String packageNo) {
        owned(sellerId, packageNo);
        s.packages.update(
                null,
                new UpdateWrapper<PackageRow>()
                        .set("printed_at", s.nowLdt())
                        .eq("package_no", packageNo)
                        .isNotNull("print_claimed_at")
                        .isNull("printed_at"));
    }

    @Override
    public void failed(long sellerId, String packageNo) {
        PackageRow p = owned(sellerId, packageNo);
        s.packages.update(
                null,
                new UpdateWrapper<PackageRow>()
                        .set("print_claimed_at", null)
                        .eq("package_no", packageNo)
                        .isNull("printed_at"));
        if (p.printAttempts != null && p.printAttempts >= MAX_ATTEMPTS) {
            log.warn("ALERT label auto print gave up, print it by hand: package={}", packageNo);
        }
    }

    private PackageRow owned(long sellerId, String packageNo) {
        PackageRow p = s.packages.selectOne(new QueryWrapper<PackageRow>().eq("package_no", packageNo));
        if (p == null || p.sellerId != sellerId || !Direction.OUTBOUND.name().equals(p.direction)) {
            throw new BizException(FulfillmentError.FUL_PACKAGE_NOT_FOUND);
        }
        return p;
    }
}
