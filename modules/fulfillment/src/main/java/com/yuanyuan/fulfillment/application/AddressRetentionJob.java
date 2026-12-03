package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.WorkOrderStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.ServiceWorkOrderRow;
import com.yuanyuan.user.api.LegalHoldApi;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 发货单与工单的收件地址到期匿名化（隐私与合规“留存期限”，取代 iteration-5 #292 的待决定；变更 #331）：
 * 终态满 2 年（updated_at）把密文快照换成只含州、邮编的新密文，读取方仍能解密（不抛异常、不需要改调用方）。
 * 法律保留跳过，解除后下一轮处理。每轮有上限，积压分多日消化。
 *
 * <p>交易模块 trade_order 的收件快照按 7 年登记（iteration-5 #330），不在本任务内，见律师清单。
 */
@Component
@Profile("worker")
public class AddressRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(AddressRetentionJob.class);

    static final String NAME = "fulfillment.address-retention";
    static final String RETENTION_KEY = "fulfillment.address-retention";
    static final Duration RETENTION = Duration.ofDays(730);
    private static final int BATCH = 500;
    private static final List<String> DELIVERY_TERMINAL = List.of(
            DeliveryStatus.DELIVERED.name(), DeliveryStatus.INTERCEPTED.name(), DeliveryStatus.CANCELLED.name());

    private final FulfillmentStore s;
    private final ServiceWorkOrderMapper orders;
    private final LegalHoldApi holds;
    private final JobHeartbeat heartbeat;

    AddressRetentionJob(FulfillmentStore s, ServiceWorkOrderMapper orders, LegalHoldApi holds, JobHeartbeat heartbeat) {
        this.s = s;
        this.orders = orders;
        this.holds = holds;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 45 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT1H")
    public void run() {
        LocalDateTime cutoff = LocalDateTime.ofInstant(s.now().minus(RETENTION), ZoneOffset.UTC);
        int deliveries = anonymizeDeliveries(cutoff);
        int workOrders = anonymizeWorkOrders(cutoff);
        if (deliveries + workOrders > 0) {
            log.info("address retention: deliveries={}, workOrders={}", deliveries, workOrders);
        }
        heartbeat.success(NAME);
    }

    int anonymizeDeliveries(LocalDateTime cutoff) {
        int done = 0;
        for (DeliveryOrderRow d : s.deliveries.selectList(new QueryWrapper<DeliveryOrderRow>()
                .in("status", DELIVERY_TERMINAL)
                .isNull("address_anonymized_at")
                .le("updated_at", cutoff)
                .orderByAsc("updated_at")
                .last("LIMIT " + BATCH))) {
            JobRound.item();
            try {
                if (holds.isHeld(LegalHoldApi.SCOPE_ORDER, d.orderNo)) {
                    continue;
                }
                LocalDateTime now = s.nowLdt();
                done += s.deliveries.update(
                        null,
                        new UpdateWrapper<DeliveryOrderRow>()
                                .set("receiver_snapshot", s.encrypt(stripped(d.receiverState, d.receiverZip), null))
                                .set("receiver_city", "")
                                // 中国地址（cn-#24）：省级名称与州同样保留，区县与区划代码清掉
                                .set("receiver_district", "")
                                .set("receiver_region_code", null)
                                .set("address_anonymized_at", now)
                                .eq("id", d.id)
                                .isNull("address_anonymized_at"));
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.warn("delivery address retention failed: delivery={}", d.deliveryNo, e);
            }
        }
        return done;
    }

    int anonymizeWorkOrders(LocalDateTime cutoff) {
        List<String> terminal = Arrays.stream(WorkOrderStatus.values())
                .filter(WorkOrderStatus::terminal)
                .map(Enum::name)
                .toList();
        int done = 0;
        for (ServiceWorkOrderRow w : orders.selectList(new QueryWrapper<ServiceWorkOrderRow>()
                .in("status", terminal)
                .isNull("address_anonymized_at")
                .le("updated_at", cutoff)
                .orderByAsc("updated_at")
                .last("LIMIT " + BATCH))) {
            JobRound.item();
            try {
                if (holds.isHeld(LegalHoldApi.SCOPE_ORDER, w.orderNo)) {
                    continue;
                }
                done += orders.update(
                        null,
                        new UpdateWrapper<ServiceWorkOrderRow>()
                                .set("address_snapshot", s.encrypt(stripped(w.serviceState, w.serviceZip), null))
                                .set("address_anonymized_at", s.nowLdt())
                                .eq("id", w.id)
                                .isNull("address_anonymized_at"));
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.warn("work order address retention failed: workOrder={}", w.workOrderNo, e);
            }
        }
        return done;
    }

    /** 只留州与邮编（这两项本来就明文存在行上）；其余置空，解密方拿到空串不报错。 */
    static PostalAddressDto stripped(String state, String zip) {
        return new PostalAddressDto("", "", "", "", "", state, zip, "US", "");
    }
}
