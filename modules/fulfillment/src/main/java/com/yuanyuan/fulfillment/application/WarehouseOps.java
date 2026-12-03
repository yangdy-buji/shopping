package com.yuanyuan.fulfillment.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentError;
import com.yuanyuan.fulfillment.api.PackageStatus;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.CreateHandoverCommand;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.HandoverView;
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
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 仓库作业：每日交接单（履约“每日交接”）与合并打印面单。
 * <ul>
 *   <li>交接：当日（洛杉矶业务日）该仓该承运商已出库未交接的包裹挂到交接批次（挂上即视为已出库，不再拦截）；USPS 向渠道申请 ScanForm，
 *       模拟服务未实现或 UPS 揽收时只生成本地批次（provider_handover_id / document_url 为空）。幂等键 (warehouseId, carrierCode, date)：同日再次生成把新出库的包裹并入同一批次</li>
 *   <li>合并打印：按包裹顺序先放一页拣货单（商品与数量、配送备注），再放该包裹的 4×6 面单；PDF 含收件地址，存 label_print_batch（24 小时后清理），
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
    private final TransactionTemplate tx;

    WarehouseOps(
            FulfillmentStore s,
            HandoverBatchMapper handovers,
            LabelBatchMapper labelBatches,
            ChannelLogisticsApi channel,
            TransactionTemplate tx) {
        this.s = s;
        this.handovers = handovers;
        this.labelBatches = labelBatches;
        this.channel = channel;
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
                .le("outbound_at", dayEnd));
        if (pending.isEmpty()) {
            HandoverBatchRow existing = existing(cmd.warehouseId(), cmd.carrierCode(), date);
            if (existing != null) {
                return view(existing);
            }
            throw new BizException(FulfillmentError.FUL_HANDOVER_EMPTY);
        }
        ChannelLogisticsApi.HandoverResult doc = new ChannelLogisticsApi.HandoverResult(null, null);
        List<String> shipmentIds = pending.stream()
                .map(p -> p.providerShipmentId)
                .filter(id -> id != null)
                .toList();
        if ("USPS".equals(cmd.carrierCode()) && !shipmentIds.isEmpty()) {
            try {
                doc = channel.createHandover(s.provider(), shipmentIds);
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

    /** 合并面单与拣货单，返回批次号（管理后台据此下载）；面单下载在事务外，只有最后的插入是一条自动提交语句。 */
    String mergeLabels(long sellerId, List<String> packageNos, long operatorId) {
        if (packageNos == null || packageNos.isEmpty() || packageNos.size() > 200) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "fulfillment.select1To200Packages"));
        }
        Map<String, List<PackageItemRow>> items = s.packageItems(packageNos);
        try (PDDocument out = new PDDocument()) {
            PDFMergerUtility merger = new PDFMergerUtility();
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
                pickSheet(out, p, items.getOrDefault(no, List.of()));
                byte[] label = channel.fetchLabel(s.providerOf(p.provider), p.labelUrl);
                try (PDDocument labelDoc = Loader.loadPDF(label)) {
                    merger.appendDocument(out, labelDoc);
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

    int purgeLabelBatches() {
        return labelBatches.delete(new QueryWrapper<LabelBatchRow>().lt("expires_at", s.nowLdt()));
    }

    private List<String> instructions(String json) {
        return com.yuanyuan.fulfillment.domain.WorkInstructions.fromJson(json);
    }

    /** 拣货单（4×6）：包裹号、运单号、商品与数量、配送备注（ASCII，非 ASCII 字符以 ? 代替）。 */
    private void pickSheet(PDDocument doc, PackageRow p, List<PackageItemRow> pis) throws IOException {
        PDPage page = new PDPage(new PDRectangle(288, 432));
        doc.addPage(page);
        List<String> lines = new ArrayList<>();
        lines.add("PICK LIST  " + p.packageNo);
        lines.add("Shipment " + p.bizNo);
        lines.add(p.carrierCode + " " + p.serviceLevel);
        lines.add("Tracking " + p.trackingNo);
        if (Boolean.TRUE.equals(p.signatureRequired)) {
            lines.add("** SIGNATURE REQUIRED **");
        }
        if (p.insuredValue != null) {
            lines.add("** INSURED " + p.insuredValue.toPlainString() + " USD **");
        }
        lines.add("");
        for (PackageItemRow pi : pis) {
            DeliveryItemRow i = s.deliveryItems.selectOne(new QueryWrapper<DeliveryItemRow>()
                    .eq("delivery_no", p.bizNo)
                    .eq("item_id", pi.itemId));
            String title = i == null ? "item " + pi.itemId : i.title;
            String gift = i != null && "GIFT".equals(i.itemType) ? " [GIFT]" : "";
            lines.add(pi.quantity.stripTrailingZeros().toPlainString() + " x " + ascii(title, 38) + gift);
        }
        var delivery = s.delivery(p.bizNo);
        String remark = delivery.shipRemark;
        if (remark != null) {
            lines.add("");
            lines.add("Note: " + ascii(remark, 40));
        }
        List<String> instructions = instructions(delivery.workInstructions);
        if (!instructions.isEmpty()) {
            lines.add("");
            instructions.forEach(t -> lines.add("!! " + ascii(t, 50)));
        }
        PDType1Font font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
            cs.beginText();
            cs.setFont(font, 9);
            cs.newLineAtOffset(14, 410);
            for (String l : lines) {
                cs.showText(l);
                cs.newLineAtOffset(0, -13);
            }
            cs.endText();
        }
    }

    static String ascii(String s, int max) {
        if (s == null) {
            return "";
        }
        String a = s.replaceAll("[^\\x20-\\x7E]", "?");
        return a.length() > max ? a.substring(0, max - 3) + "..." : a;
    }
}
