import { useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import {
  App,
  Form,
  Input,
  InputNumber,
  Modal,
  Select,
  Space,
  Switch,
  Table,
} from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { tradeAdminApi, type OrderDetail } from "../../api";
import {
  AFS_REASON,
  AFS_TYPE,
  AFS_DEFAULT_REASON,
  AFS_REASON_TYPES,
  aftersaleAdminApi,
  fmt,
  orderShipped,
} from "./aftersaleApi";
import { t } from "../../i18n";

/** 代客创建售后与商家主动退款弹窗（从 AftersalePage 拆出）。 */
/**
 * 代客创建（客服按买家诉求；强制退款跳过审核）与卖家主动退款（缺货、无法发货）。
 * 输入子单号后加载订单商品行，逐行填本次件数（不超过下单件数），不再手填内部 itemId（变更 iteration-5 #770）。
 */
export function CreateModal({
  mode,
  onClose,
  onCreated,
}: {
  mode: "onBehalf" | "sellerRefund";
  onClose: () => void;
  /** 创建成功（不含转入复核）后回调新售后单号，列表据此切到“全部”并打开详情。 */
  onCreated?: (aftersaleNo: string) => void;
}) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [form] = Form.useForm();
  const [order, setOrder] = useState<OrderDetail>();
  const [loading, setLoading] = useState(false);
  const [qty, setQty] = useState<Record<string, number>>({});
  const load = async () => {
    const orderNo = String(form.getFieldValue("orderNo") ?? "").trim();
    if (!orderNo) return;
    setLoading(true);
    try {
      const o = await tradeAdminApi.order(orderNo);
      setOrder(o);
      // 只有一行商品时缺省整行件数（后台验收 2026-12-18：缺省 0 时一定要手动改才能提交）
      const only = o.lines?.length === 1 ? o.lines[0] : undefined;
      setQty(only?.itemId ? { [only.itemId]: Number(only.quantity ?? 0) } : {});
      if (mode === "onBehalf") {
        // 按订单是否已发货预选类型与适用的原因（走查 FC-2，变更 5-#795）
        const type = orderShipped(o.status) ? "REFUND_ONLY_SHIPPED" : "REFUND_ONLY_UNSHIPPED";
        form.setFieldsValue({ type, reasonCode: AFS_DEFAULT_REASON[type] });
      }
    } catch (e) {
      setOrder(undefined);
      message.error(errorMessage(e, t("订单加载失败")));
    } finally {
      setLoading(false);
    }
  };
  const type = Form.useWatch("type", form) as string | undefined;
  // 已加载订单时：未发货只能仅退款（未发货），已发货不能选它；原因只列适用于所选类型的（缺货退款固定为未发货类）
  const shipped = order ? orderShipped(order.status) : undefined;
  const typeOptions = Object.entries(AFS_TYPE)
    .filter(([value]) => shipped === undefined || (value === "REFUND_ONLY_UNSHIPPED") !== shipped)
    .map(([value, label]) => ({ value, label }));
  const reasonType = mode === "onBehalf" ? type : "REFUND_ONLY_UNSHIPPED";
  const reasonOptions = Object.entries(AFS_REASON)
    .filter(([value]) => !reasonType || AFS_REASON_TYPES[value]?.includes(reasonType))
    .map(([value, text]) => ({ value, label: text }));
  const submit = async () => {
    const v = await form.validateFields();
    if (!order || order.orderNo !== String(v.orderNo).trim()) {
      message.error(t("请先加载该子单的商品"));
      return;
    }
    const items = Object.entries(qty)
      .filter(([, n]) => n > 0)
      .map(([itemId, n]) => ({ itemId, quantity: String(n) }));
    if (items.length === 0) {
      message.error(t("请至少为一个商品填写件数"));
      return;
    }
    try {
      const orderNo = order.orderNo ?? "";
      const r =
        mode === "onBehalf"
          ? await aftersaleAdminApi.onBehalf({
              orderNo,
              type: v.type,
              items,
              reasonCode: v.reasonCode,
              description: v.description,
              caseNo: v.caseNo,
              force: !!v.force,
            })
          : await aftersaleAdminApi.sellerRefund({ orderNo, items, reasonCode: v.reasonCode ?? "OUT_OF_STOCK", description: v.description });
      if (r.reviewStatus === "PENDING") {
        // 同一订单强制退款累计超过复核阈值：只登记待复核，另一名有强制退款权限的员工通过后才执行（迭代 4 #123）
        message.info(t("金额超过复核阈值，已提交复核 {{value}}，需另一名有强制退款权限的员工复核", { value: r.reviewNo ?? "" }));
        await qc.invalidateQueries({ queryKey: ["force-refund-reviews"] });
      } else {
        message.success(t("已创建 {{aftersaleNo}}", { aftersaleNo: r.aftersaleNo }));
      }
      await qc.invalidateQueries({ queryKey: ["aftersales"] });
      onClose();
      if (r.reviewStatus !== "PENDING" && r.aftersaleNo) onCreated?.(r.aftersaleNo);
    } catch (e) {
      message.error(errorMessage(e, t("创建失败")));
    }
  };
  return (
    <Modal open width={720} title={mode === "onBehalf" ? t("代客创建售后") : t("缺货退款")} onCancel={onClose} onOk={submit} okText={t("创建")}>
      <Form form={form} layout="vertical" initialValues={{ type: "REFUND_ONLY_SHIPPED", reasonCode: mode === "onBehalf" ? "OTHER" : "OUT_OF_STOCK" }}>
        <Form.Item label={t("子单号")} required>
          <Space.Compact style={{ width: "100%" }}>
            <Form.Item name="orderNo" noStyle rules={[{ required: true, whitespace: true }]}>
              <Input aria-label={t("子单号")} onPressEnter={load} />
            </Form.Item>
            <Button onClick={load} loading={loading}>
              {t("加载商品")}</Button>
          </Space.Compact>
        </Form.Item>
        {order && (
          <Table
            size="small"
            rowKey={(l) => l.itemId ?? ""}
            pagination={false}
            style={{ marginBottom: 16 }}
            dataSource={order.lines ?? []}
            columns={[
              { title: t("商品"), render: (_: unknown, l) => [l.title, (l.saleAttrs ?? []).join(" / ")].filter(Boolean).join(" · ") },
              { title: t("下单件数"), dataIndex: "quantity" },
              { title: t("实付"), render: (_: unknown, l) => fmt(l.payAmount) },
              {
                title: t("本次件数"),
                render: (_: unknown, l) => (
                  <InputNumber
                    aria-label={t("本次件数 {{title}}", { title: l.title ?? "" })}
                    min={0}
                    max={Number(l.quantity ?? 0)}
                    precision={0}
                    value={qty[l.itemId ?? ""] ?? 0}
                    onChange={(n) => setQty((q) => ({ ...q, [l.itemId ?? ""]: Number(n ?? 0) }))}
                  />
                ),
              },
            ]}
          />
        )}
        {mode === "onBehalf" && (
          <Form.Item name="type" label={t("类型")}>
            <Select
              aria-label={t("类型")}
              options={typeOptions}
              onChange={(type: string) => {
                const reason = form.getFieldValue("reasonCode") as string | undefined;
                if (!reason || !AFS_REASON_TYPES[reason]?.includes(type)) form.setFieldsValue({ reasonCode: AFS_DEFAULT_REASON[type] });
              }}
            />
          </Form.Item>
        )}
        <Form.Item name="reasonCode" label={t("原因")}>
          <Select aria-label={t("原因")} showSearch optionFilterProp="label" options={reasonOptions} />
        </Form.Item>
        <Form.Item name="description" label={t("说明")}>
          <Input aria-label={t("说明")} />
        </Form.Item>
        {mode === "onBehalf" && (
          <>
            <Form.Item name="caseNo" label={t("客服工单号")}>
              <Input aria-label={t("客服工单号")} />
            </Form.Item>
            <Form.Item name="force" label={t("强制退款（需 aftersale:force_refund）")} valuePropName="checked">
              <Switch aria-label={t("强制退款")} />
            </Form.Item>
          </>
        )}
      </Form>
    </Modal>
  );
}
