package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.infrastructure.LabelFileMapper;
import com.yuanyuan.fulfillment.infrastructure.LabelFileRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

/**
 * 面单文件留存（cn-#93）：快递鸟的顺丰面单 PDF 只在下单后 24 小时内取得到，隔天或周末后再打印会失败，所以打单成功后立即取回保存，
 * 合并打印读已存的。没取到的由任务 fulfillment.label-file-fetch 在 24 小时内重试，打印时也会再取一次。
 *
 * <p>只存地址不是 http(s) 链接的 PDF 面单（要经提供方按运单引用换取文件）；EasyPost 的面单地址长期可下载，照旧打印时下载。
 * 文件含收件地址，加密后存 package_label_file，{@link #TTL} 后清理，只经合并打印（管理后台鉴权）读出。
 */
@Component
class LabelFiles {

    private static final Logger log = LoggerFactory.getLogger(LabelFiles.class);
    static final Duration TTL = Duration.ofDays(30);
    static final Duration FETCH_WINDOW = Duration.ofHours(24);

    private final FulfillmentStore s;
    private final LabelFileMapper files;
    private final ChannelLogisticsApi channel;

    LabelFiles(FulfillmentStore s, LabelFileMapper files, ChannelLogisticsApi channel) {
        this.s = s;
        this.files = files;
        this.channel = channel;
    }

    static boolean storable(PackageRow p) {
        return p.labelUrl != null && "PDF".equals(p.labelFormat) && !p.labelUrl.startsWith("http");
    }

    /** 打单后取回保存（在数据库事务之外调用）；失败只记日志，不影响打单结果。 */
    void keep(PackageRow p) {
        if (!storable(p)) {
            return;
        }
        try {
            load(p);
        } catch (RuntimeException e) {
            log.warn("label file not stored yet: package={} error={}", p.packageNo, e.toString());
        }
    }

    /** 面单 PDF：已存的直接读；没存的向提供方取，要留存的顺便存下。 */
    byte[] load(PackageRow p) {
        if (!storable(p)) {
            return channel.fetchLabel(s.providerOf(p.provider), p.labelUrl);
        }
        LabelFileRow stored = files.selectById(p.packageNo);
        if (stored != null) {
            return s.open(stored.content);
        }
        byte[] pdf = channel.fetchLabel(s.providerOf(p.provider), p.labelUrl);
        if (!isPdf(pdf)) {
            throw new IllegalStateException("label file is not a pdf: " + p.packageNo);
        }
        LabelFileRow f = new LabelFileRow();
        f.packageNo = p.packageNo;
        f.content = s.seal(pdf);
        f.createdAt = s.nowLdt();
        f.expiresAt = s.ldt(s.now().plus(TTL));
        try {
            files.insert(f);
        } catch (DuplicateKeyException e) {
            // 打印与重试任务同时取回：已有一份，内容相同
        }
        return pdf;
    }

    /** 补取 24 小时内打单、还没存下面单文件的待出库包裹（idx_status_labeled），逐个隔离异常；返回取回数。 */
    int fetchMissing(int limit) {
        List<PackageRow> missing = s.packages.selectList(new QueryWrapper<PackageRow>()
                .eq("status", PackageStatus.LABELED.name())
                .gt("labeled_at", s.ldt(s.now().minus(FETCH_WINDOW)))
                .eq("direction", Direction.OUTBOUND.name())
                .eq("label_format", "PDF")
                .notLikeRight("label_url", "http")
                .notExists("SELECT 1 FROM package_label_file f WHERE f.package_no = `package`.package_no")
                .orderByAsc("labeled_at")
                .last("LIMIT %d".formatted(limit)));
        int stored = 0;
        for (PackageRow p : missing) {
            JobRound.item();
            try {
                load(p);
                stored++;
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.warn("label file fetch failed: package={} error={}", p.packageNo, e.toString());
            }
        }
        return stored;
    }

    int purge() {
        return files.delete(new QueryWrapper<LabelFileRow>().lt("expires_at", s.nowLdt()));
    }

    private static boolean isPdf(byte[] b) {
        return b != null && b.length > 4 && b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F';
    }
}
