package com.yuanyuan.fulfillment.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 履约定时任务（worker 角色，@SchedulerLock + 心跳；登记在专题“超时与定时任务”）。截止时间以业务表字段为准，扫表 + 读时判定：
 * 每个任务只调用所属领域服务的一个入口，其他模块监听发出的事件。
 */
@Component
@Profile("worker")
public class FulfillmentJobs {

    static final String AUTO_LABEL = "fulfillment.auto-label";
    static final String SHIP_OVERDUE = "fulfillment.ship-overdue";
    static final String DELAY_CONSENT = "fulfillment.delay-consent";
    static final String TRACKING_POLL = "fulfillment.tracking-poll";
    static final String PACKAGE_LOST = "fulfillment.package-lost";
    static final String LABELED_NOT_SHIPPED = "fulfillment.labeled-not-shipped";
    static final String VOID_RETRY = "fulfillment.void-retry";
    static final String PICKUP_CHECK = "fulfillment.pickup-check";
    static final String LABEL_BATCH_PURGE = "fulfillment.label-batch-purge";
    static final String LABEL_FILE_FETCH = "fulfillment.label-file-fetch";
    static final String CLAIM_DEADLINE = "fulfillment.claim-deadline";
    static final String SUPPLIER_HANDOFF = "fulfillment.supplier-handoff";
    static final String DROPSHIP_DELIVERY_CHECK = "fulfillment.dropship-delivery-check";

    static final String PICKUP_EXPIRY = "fulfillment.pickup-expiry";

    static final String INSTANT_RIDERS = "fulfillment.instant-riders";

    static final String ACTUAL_SHIPPING_COST = "fulfillment.actual-shipping-cost";

    private final LabelService labels;
    private final DelayService delays;
    private final TrackingService tracking;
    private final VoidService voids;
    private final SellerShipService sellerShip;
    private final WarehouseOps warehouseOps;
    private final LabelFiles labelFiles;
    private final ClaimDeadlineReminder claims;
    private final JobHeartbeat heartbeat;
    private final SupplierHandoffService handoffs;
    private final DropshipIssueService dropshipIssues;
    private final ShippingCosts shippingCosts;
    private final PickupDesk pickups;
    private final InstantRiders riders;

    FulfillmentJobs(
            LabelService labels,
            DelayService delays,
            TrackingService tracking,
            VoidService voids,
            SellerShipService sellerShip,
            WarehouseOps warehouseOps,
            LabelFiles labelFiles,
            ClaimDeadlineReminder claims,
            JobHeartbeat heartbeat,
            SupplierHandoffService handoffs,
            DropshipIssueService dropshipIssues,
            ShippingCosts shippingCosts,
            PickupDesk pickups,
            InstantRiders riders) {
        this.labels = labels;
        this.delays = delays;
        this.tracking = tracking;
        this.voids = voids;
        this.sellerShip = sellerShip;
        this.warehouseOps = warehouseOps;
        this.labelFiles = labelFiles;
        this.claims = claims;
        this.heartbeat = heartbeat;
        this.handoffs = handoffs;
        this.dropshipIssues = dropshipIssues;
        this.shippingCosts = shippingCosts;
        this.pickups = pickups;
        this.riders = riders;
    }

    /** 即时配送：叫骑手、撤回、查单兜底与没人接单提醒（instant_dispatch.next_action_at，idx_due；变更 cn-#170）。 */
    @Scheduled(cron = "*/15 * * * * *")
    @SchedulerLock(name = INSTANT_RIDERS, lockAtMostFor = "PT5M")
    public void instantRiders() {
        riders.run(50);
        heartbeat.success(INSTANT_RIDERS);
    }

    /** 门店自提到期提醒与到期退款（pickup_order.hold_until，idx_hold；变更 cn-#144）。 */
    @Scheduled(cron = "35 */5 * * * *")
    @SchedulerLock(name = PICKUP_EXPIRY, lockAtMostFor = "PT4M")
    public void pickupExpiry() {
        pickups.scan(200);
        heartbeat.success(PICKUP_EXPIRY);
    }

    /** 冷静期后自动打单（delivery_order.auto_label_at，idx_auto_label）。 */
    @Scheduled(cron = "20 * * * * *")
    @SchedulerLock(name = AUTO_LABEL, lockAtMostFor = "PT10M")
    public void autoLabel() {
        labels.autoLabelDue(100);
        heartbeat.success(AUTO_LABEL);
    }

    /** 发货超期与 FTC 延迟通知（delivery_order.current_ship_by）。 */
    @Scheduled(cron = "0 */10 * * * *")
    @SchedulerLock(name = SHIP_OVERDUE, lockAtMostFor = "PT9M")
    public void shipOverdue() {
        delays.scanOverdue(200);
        heartbeat.success(SHIP_OVERDUE);
    }

    /** 延迟通知回复截止（delivery_delay_notice.consent_deadline_at）。 */
    @Scheduled(cron = "0 5 * * * *")
    @SchedulerLock(name = DELAY_CONSENT, lockAtMostFor = "PT30M")
    public void delayConsent() {
        delays.resolveExpired(500);
        heartbeat.success(DELAY_CONSENT);
    }

    /** 轨迹轮询兜底（package.last_track_at，idx_track_poll）。 */
    @Scheduled(cron = "0 40 */6 * * *")
    @SchedulerLock(name = TRACKING_POLL, lockAtMostFor = "PT2H")
    public void trackingPoll() {
        tracking.poll(500);
        heartbeat.success(TRACKING_POLL);
    }

    /** 丢件判定（package.last_track_at）。 */
    @Scheduled(cron = "0 13 * * * *")
    @SchedulerLock(name = PACKAGE_LOST, lockAtMostFor = "PT30M")
    public void packageLost() {
        tracking.markLost(500);
        heartbeat.success(PACKAGE_LOST);
    }

    /** 已打单 48 小时未出库告警（package.labeled_at）。 */
    @Scheduled(cron = "0 27 * * * *")
    @SchedulerLock(name = LABELED_NOT_SHIPPED, lockAtMostFor = "PT30M")
    public void labeledNotShipped() {
        tracking.alertLabeledNotShipped(500);
        heartbeat.success(LABELED_NOT_SHIPPED);
    }

    /** 面单作废提交重试（package.void_status = REQUESTED）。 */
    @Scheduled(cron = "45 */10 * * * *")
    @SchedulerLock(name = VOID_RETRY, lockAtMostFor = "PT9M")
    public void voidRetry() {
        voids.retryPending();
        heartbeat.success(VOID_RETRY);
    }

    /** 商家配送发货后无揽收（delivery_order.shipped_at + pickup_check_status）。 */
    @Scheduled(cron = "0 */30 * * * *")
    @SchedulerLock(name = PICKUP_CHECK, lockAtMostFor = "PT20M")
    public void pickupCheck() {
        sellerShip.checkPickup(500);
        heartbeat.success(PICKUP_CHECK);
    }

    /** 补取还没存下的面单文件（下单后 24 小时内有效，cn-#93），每 10 分钟。 */
    @Scheduled(cron = "15 */10 * * * *")
    @SchedulerLock(name = LABEL_FILE_FETCH, lockAtMostFor = "PT30M")
    public void labelFileFetch() {
        labelFiles.fetchMissing(100);
        heartbeat.success(LABEL_FILE_FETCH);
    }

    /** 揽收后查实际运费并按差额入账（package.picked_up_at、cost_next_query_at；开关 fulfillment.actual-shipping-cost，cn-#126）。 */
    @Scheduled(cron = "0 33 * * * *")
    @SchedulerLock(name = ACTUAL_SHIPPING_COST, lockAtMostFor = "PT50M")
    public void actualShippingCost() {
        shippingCosts.collect();
        heartbeat.success(ACTUAL_SHIPPING_COST);
    }

    /** 合并打印批次与留存面单文件清理（label_print_batch、package_label_file 的 expires_at），站点业务日时区 03:53。 */
    @Scheduled(cron = "0 53 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = LABEL_BATCH_PURGE, lockAtMostFor = "PT30M")
    public void labelBatchPurge() {
        warehouseOps.purgeLabelBatches();
        heartbeat.success(LABEL_BATCH_PURGE);
    }

    /** 承运商理赔截止前 7 天提醒（package.claim_deadline_at，idx_claim_deadline；ClaimDeadlineJob，变更 iteration-4 #381），站点业务日时区 08:17。 */
    @Scheduled(cron = "0 17 8 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = CLAIM_DEADLINE, lockAtMostFor = "PT30M")
    public void claimDeadline() {
        claims.remind(500);
        heartbeat.success(CLAIM_DEADLINE);
    }

    /** 直发发货单冷静期后交给供应链建采购单（delivery_order.auto_label_at，idx_delivery_ship_mode_due；平台 SPI S6，开关 supply.handoff）。 */
    @Scheduled(cron = "50 * * * * *")
    @SchedulerLock(name = SUPPLIER_HANDOFF, lockAtMostFor = "PT10M")
    public void supplierHandoff() {
        handoffs.runDue();
        heartbeat.success(SUPPLIER_HANDOFF);
    }

    /**
     * 直发签收兜底（package.outbound_at + delivery_order.promised_delivery_latest；平台 SPI S8 #398，开关 supply.handoff）：过了承诺送达上限 +
     * N 天仍无签收，供应商已报告签收的按报告推进，否则置待办 DELIVERY_UNCONFIRMED。
     */
    @Scheduled(cron = "0 47 * * * *")
    @SchedulerLock(name = DROPSHIP_DELIVERY_CHECK, lockAtMostFor = "PT30M")
    public void dropshipDeliveryCheck() {
        dropshipIssues.checkDeliveries(500);
        heartbeat.success(DROPSHIP_DELIVERY_CHECK);
    }
}
