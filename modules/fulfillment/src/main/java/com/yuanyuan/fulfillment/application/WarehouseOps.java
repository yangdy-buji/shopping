package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.CreateHandoverCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.HandoverView;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.PrintContent;
import com.yuanyuan.fulfillment.domain.DelayPolicy;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.HandoverBatchMapper;
import com.yuanyuan.fulfillment.infrastructure.HandoverBatchRow;
import com.yuanyuan.fulfillment.infrastructure.LabelBatchMapper;
import com.yuanyuan.fulfillment.infrastructure.LabelBatchRow;
import com.yuanyuan.fulfillment.infrastructure.PackageItemRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 仓库作业：每日交接单（履约“每日交接”）与合并打印面单。
 * <ul>
 *   <li>交接：当日（站点业务日）该仓该承运商已出库未交接的包裹挂到交接批次（挂上即视为已出库，不再拦截）；USPS 向渠道申请 ScanForm，
 *       模拟服务未实现或 UPS 揽收时只生成本地批次（provider_handover_id / document_url 为空）。幂等键 (warehouseId, carrierCode, date)：同日再次生成把新出库的包裹并入同一批次</li>
 *   <li>合并打印：按包裹顺序先放一页拣货单（商品与数量、配送备注），再放该包裹的 4×6 面单（{@link LabelFiles}）；PDF 含收件地址，存 label_print_batch（24 小时后清理），
 *       只经管理后台鉴权下载，不放公开存储（变更 #45）</li>
 * </ul>
 */
@Component
class WarehouseOps {

    private static final Logger log = LoggerFactory.getLogger(WarehouseOps.class);
    static final Duration BATCH_TTL = Duration.ofHours(24);

    private final FulfillmentStore s;
    private final HandoverBatchMapper handovers;
    private final LabelBatchMapper labelBatches;
    private final ChannelLogisticsApi channel;
    private final LabelFiles files;
    private final TransactionTemplate tx;

    WarehouseOps(
            FulfillmentStore s,
            HandoverBatchMapper handovers,
            LabelBatchMapper labelBatches,
            ChannelLogisticsApi channel,
            LabelFiles files,
            TransactionTemplate tx) {
        this.s = s;
        this.handovers = handovers;
        this.labelBatches = labelBatches;
        this.channel = channel;
        this.files = files;
        this.tx = tx;
    }

    /**
     * 三段式，不把外部调用包在事务里：① 选出待交接包裹（不加锁）；② 事务外向渠道申请 ScanForm；③ 短事务建（或取）批次，
     * 以 handover_batch_no IS NULL 为条件挂包裹，按实际挂上的数量累计（并发生成时同一包裹只进一个批次）。
     */
    HandoverView createHandover(CreateHandoverCommand cmd) {
        if (cmd == null || cmd.carrierCode() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT);
        }
        LocalDate date = cmd.date() == null ? s.today() : cmd.date();
        LocalDateTime dayEnd = FulfillmentStore.ldt(DelayPolicy.endOfDay(date));
        List<PackageRow> pending = s.packages.selectList(new QueryWrapper<PackageRow>()
                .eq("seller_id", cmd.sellerId())
                .eq("warehouse_id", cmd.warehouseId())
                .eq("carrier_code", cmd.carrierCode())
                .eq("direction", Direction.OUTBOUND.name())
                .eq("status", PackageStatus.OUTBOUND.name())
                .isNull("handover_batch_no")
                // 手工录运单号的包裹不由本仓交接（与 DeliveryQueries.OPEN_HANDOVER 同一口径）
                .isNotNull("provider")
                .le("outbound_at", dayEnd));
        if (pending.isEmpty()) {
            HandoverBatchRow existing = existing(cmd.warehouseId(), cmd.carrierCode(), date);
            if (existing != null) {
                return view(existing);
            }
            throw new BizException(FulfillmentError.FUL_HANDOVER_EMPTY);
        }
        ChannelLogisticsApi.HandoverResult doc = new ChannelLogisticsApi.HandoverResult(null, null);
        // 一张交接单只属于一个提供方：切换前后的包裹混在一起时按第一个包裹的提供方出单，其余只做本地交接（cn-#126）
        String provider = pending.getFirst().provider;
        List<String> shipmentIds = pending.stream()
                .filter(p -> provider.equals(p.provider))
                .map(p -> p.providerShipmentId)
                .filter(id -> id != null)
                .toList();
        if ("USPS".equals(cmd.carrierCode()) && !shipmentIds.isEmpty()) {
            try {
                doc = channel.createHandover(provider, shipmentIds);
            } catch (BizException e) {
                log.warn("scan form failed, local handover only: warehouse={} error={}", cmd.warehouseId(), e.code());
            }
        }
        ChannelLogisticsApi.HandoverResult form = doc;
        HandoverBatchRow saved = tx.execute(t -> {
            HandoverBatchRow batch = existing(cmd.warehouseId(), cmd.carrierCode(), date);
            if (batch == null) {
                batch = new HandoverBatchRow();
                batch.id = s.ids.nextId();
                batch.batchNo = "HB" + batch.id;
                batch.sellerId = cmd.sellerId();
                batch.warehouseId = cmd.warehouseId();
                batch.carrierCode = cmd.carrierCode();
                batch.providerHandoverId = form.providerHandoverId();
                batch.documentUrl = form.documentUrl();
                batch.packageCount = 0;
                batch.handoverDate = date;
                batch.createdBy = cmd.operatorId();
                batch.createdAt = s.nowLdt();
                try {
                    handovers.insert(batch);
                } catch (DuplicateKeyException e) {
                    batch = existing(cmd.warehouseId(), cmd.carrierCode(), date);
                }
            }
            int attached = 0;
            for (PackageRow p : pending) {
                attached += s.packages.update(
                        null,
                        new UpdateWrapper<PackageRow>()
                                .set("handover_batch_no", batch.batchNo)
                                .set("updated_at", s.nowLdt())
                                .eq("package_no", p.packageNo)
                                .isNull("handover_batch_no"));
            }
            handovers.update(
                    null,
                    new UpdateWrapper<HandoverBatchRow>()
                            .setSql("package_count = package_count + {0}", attached)
                            .set(form.documentUrl() != null, "document_url", form.documentUrl())
                            .set(form.providerHandoverId() != null, "provider_handover_id", form.providerHandoverId())
                            .eq("id", batch.id));
            return handovers.selectById(batch.id);
        });
        return view(saved);
    }

    private HandoverBatchRow existing(long warehouseId, String carrierCode, LocalDate date) {
        return handovers.selectOne(new QueryWrapper<HandoverBatchRow>()
                .eq("warehouse_id", warehouseId)
                .eq("carrier_code", carrierCode)
                .eq("handover_date", date));
    }

    List<HandoverView> listHandovers(long sellerId, Long warehouseId, LocalDate date) {
        return handovers
                .selectList(new QueryWrapper<HandoverBatchRow>()
                        .eq("seller_id", sellerId)
                        .eq(warehouseId != null, "warehouse_id", warehouseId)
                        .eq(date != null, "handover_date", date)
                        .orderByDesc("id")
                        .last("LIMIT 100"))
                .stream()
                .map(WarehouseOps::view)
                .toList();
    }

    static HandoverView view(HandoverBatchRow b) {
        return new HandoverView(b.batchNo, b.warehouseId, b.carrierCode, b.handoverDate, b.packageCount, b.documentUrl);
    }

    // ---------------- 合并打印 ----------------

    /** 人工打印过的面单不再自动打印（cn-#165）；重复打印保留第一次的时刻。 */
    private void markPrinted(long sellerId, List<String> packageNos) {
        s.packages.update(
                null,
                new UpdateWrapper<PackageRow>()
                        .set("printed_at", s.nowLdt())
                        .in("package_no", packageNos)
                        .eq("seller_id", sellerId)
                        .isNull("printed_at"));
    }

    /** 按打印内容（面单、拣货单或两者，cn-#161）合并成一个 PDF，返回批次号（管理后台据此下载）；面单下载在事务外，只有最后的插入是一条自动提交语句。 */
    String mergeLabels(long sellerId, List<String> packageNos, PrintContent content, long operatorId) {
        if (packageNos == null || packageNos.isEmpty() || packageNos.size() > 200) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.select1To200Packages"));
        }
        Map<String, List<PackageItemRow>> items = s.packageItems(packageNos);
        try (PDDocument out = new PDDocument()) {
            PDFMergerUtility merger = new PDFMergerUtility();
            PickSheets sheets = new PickSheets(out);
            for (String no : packageNos) {
                PackageRow p = s.pkg(no);
                // 只合并 PDF 面单；中国站非顺丰快递公司只有 HTML 打印模板，打印组件另做（cn-#33、#34）
                if (p.sellerId != sellerId
                        || p.labelUrl == null
                        || "HTML".equals(p.labelFormat)
                        || PackageStatus.VOIDED.name().equals(p.status)) {
                    throw new BizException(
                            FulfillmentError.FUL_PACKAGE_NOT_FOUND,
                            MessageText.variant(FulfillmentError.FUL_PACKAGE_NOT_FOUND, "noPrintableLabel", no));
                }
                if (content != PrintContent.LABEL) {
                    sheets.add(pickLines(p, items.getOrDefault(no, List.of())));
                }
                if (content != PrintContent.PICK_LIST) {
                    try (PDDocument labelDoc = Loader.loadPDF(files.load(p))) {
                        merger.appendDocument(out, labelDoc);
                    }
                }
            }
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            out.save(buf);
            LabelBatchRow b = new LabelBatchRow();
            b.batchNo = s.no("LB");
            b.sellerId = sellerId;
            b.packageNos = FulfillmentStore.json(packageNos);
            b.content = buf.toByteArray();
            b.createdBy = operatorId;
            b.createdAt = s.nowLdt();
            b.expiresAt = s.ldt(s.now().plus(BATCH_TTL));
            labelBatches.insert(b);
            if (content != PrintContent.PICK_LIST) {
                markPrinted(sellerId, packageNos);
            }
            return b.batchNo;
        } catch (IOException e) {
            throw new BizException(
                    FulfillmentError.FUL_LABEL_FAILED,
                    MessageText.variant(FulfillmentError.FUL_LABEL_FAILED, "couldNotMergeLabels"),
                    e);
        }
    }

    byte[] labelBatch(long sellerId, String batchNo) {
        LabelBatchRow b = labelBatches.selectById(batchNo);
        if (b == null || b.sellerId != sellerId || b.expiresAt.isBefore(s.nowLdt())) {
            throw new BizException(
                    FulfillmentError.FUL_PACKAGE_NOT_FOUND,
                    MessageText.variant(FulfillmentError.FUL_PACKAGE_NOT_FOUND, "labelBatchNotFoundOr"));
        }
        return b.content;
    }

    /** 清理过期的合并打印批次与留存的面单文件。 */
    int purgeLabelBatches() {
        return files.purge() + labelBatches.delete(new QueryWrapper<LabelBatchRow>().lt("expires_at", s.nowLdt()));
    }

    private List<String> instructions(String json) {
        return com.yuanyuan.fulfillment.domain.WorkInstructions.fromJson(json);
    }

    /** 拣货单的内容：包裹号、发货单、运单号、商品与数量、配送备注；中国站用中文抬头（cn-#93）。 */
    private List<String> pickLines(PackageRow p, List<PackageItemRow> pis) {
        boolean cn = SiteContext.chinaSite();
        List<String> lines = new ArrayList<>();
        lines.add((cn ? "拣货单  " : "PICK LIST  ") + p.packageNo);
        lines.add((cn ? "发货单 " : "Shipment ") + p.bizNo);
        lines.add(p.carrierCode + " " + p.serviceLevel);
        lines.add((cn ? "运单号 " : "Tracking ") + p.trackingNo);
        if (Boolean.TRUE.equals(p.signatureRequired)) {
            lines.add(cn ? "** 须本人签收 **" : "** SIGNATURE REQUIRED **");
        }
        if (p.insuredValue != null) {
            lines.add("** " + (cn ? "保价 " : "INSURED ") + p.insuredValue.toPlainString() + " " + p.currency + " **");
        }
        lines.add("");
        for (PackageItemRow pi : pis) {
            DeliveryItemRow i = s.deliveryItems.selectOne(new QueryWrapper<DeliveryItemRow>()
                    .eq("delivery_no", p.bizNo)
                    .eq("item_id", pi.itemId));
            String title = i == null ? "item " + pi.itemId : i.title;
            String gift = i != null && "GIFT".equals(i.itemType) ? (cn ? "[赠品] " : "[GIFT] ") : "";
            lines.add(pi.quantity.stripTrailingZeros().toPlainString() + " x " + gift + title);
        }
        var delivery = s.delivery(p.bizNo);
        if (delivery.shipRemark != null) {
            lines.add("");
            lines.add((cn ? "备注：" : "Note: ") + delivery.shipRemark);
        }
        List<String> instructions = instructions(delivery.workInstructions);
        if (!instructions.isEmpty()) {
            lines.add("");
            instructions.forEach(t -> lines.add("!! " + t));
        }
        return lines;
    }
}
