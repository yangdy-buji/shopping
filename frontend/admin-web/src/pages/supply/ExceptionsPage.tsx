import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Form, Input, Modal, Radio, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { codeText, label } from "../../dict";
import { FeatureOffNotice } from "../../featureFlags";
import { t } from "../../i18n";
import {
  DELIVERY_ISSUE,
  type DeliveryIssue,
  EXCEPTION_STATUS,
  EXCEPTION_TYPE,
  RESOLUTION,
  type SupplyException,
  supplyApi,
  time,
  useSupplyPerms,
} from "./supplyApi";

const overdue = (s?: string | null) => !!s && new Date(s).getTime() < Date.now();

/** 供应链异常工单：认领、处理（重试、换源、关闭并说明；人工拦截工单关闭时须给拦截结果）。 */
function Tickets({ canOperate }: { canOperate: boolean }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [status, setStatus] = useState("OPEN");
  const [type, setType] = useState<string>();
  const [resolving, setResolving] = useState<SupplyException | null>(null);
  const [busy, setBusy] = useState(false);
  const [form] = Form.useForm();
  const action = Form.useWatch("action", form) as string | undefined;
  const list = useQuery({ meta: { silentError: true }, queryKey: ["supply-exceptions", status, type], queryFn: () => supplyApi.exceptions({ status, type }) });
  const refresh = () => qc.invalidateQueries({ queryKey: ["supply-exceptions"] });

  const claim = async (e: SupplyException) => {
    try {
      await supplyApi.claim(e);
      message.success(t("已认领"));
      void refresh();
    } catch (err) {
      message.error(errorMessage(err, t("操作失败")));
    }
  };

  const submit = async () => {
    if (!resolving) return;
    const v = await form.validateFields();
    setBusy(true);
    try {
      await supplyApi.resolve(resolving.id!, {
        version: resolving.version!,
        action: v.action,
        note: v.note,
        interceptSucceeded: resolving.type === "CANCEL_INTERCEPT" && v.action === "CLOSE" ? v.interceptSucceeded : undefined,
      });
      message.success(t("已处理"));
      setResolving(null);
      void refresh();
    } catch (err) {
      message.error(errorMessage(err, t("操作失败")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <Space style={{ marginBottom: 12 }} wrap>
        <Radio.Group value={status} onChange={(e) => setStatus(e.target.value)} optionType="button" options={Object.entries(EXCEPTION_STATUS).map(([value, l]) => ({ value, label: l }))} />
        <Select allowClear placeholder={t("全部类型")} style={{ width: 200 }} value={type} onChange={setType} options={Object.entries(EXCEPTION_TYPE).map(([value, l]) => ({ value, label: l }))} />
      </Space>
      {list.error && <Alert type="error" showIcon message={errorMessage(list.error, t("加载失败"))} />}
      <Table<SupplyException>
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 384px)" }}
        rowKey="id"
        loading={list.isPending}
        dataSource={list.data ?? []}
        columns={[
          { title: t("类型"), dataIndex: "type", render: (v: string) => codeText(EXCEPTION_TYPE, v) },
          { title: t("对象"), key: "ref", render: (_: unknown, e) => <code>{`${e.refType}:${e.refId}`}</code> },
          { title: t("原因码"), dataIndex: "reasonCode", render: (v?: string) => v ?? "-" },
          { title: t("说明"), dataIndex: "detail", ellipsis: true },
          { title: t("指派人"), dataIndex: "assignee", render: (v?: string) => v ?? "-" },
          { title: t("状态"), dataIndex: "status", render: (v: string) => label(EXCEPTION_STATUS, v) },
          {
            title: t("SLA 截止"),
            dataIndex: "slaDueAt",
            render: (v: string, e) => (e.status !== "RESOLVED" && overdue(v) ? <Tag color="red">{time(v)}</Tag> : time(v)),
          },
          { title: t("处理结果"), dataIndex: "resolution", render: (v?: string, e?: SupplyException) => (v ? `${label(RESOLUTION, v)} ${e?.resolveNote ?? ""}` : "-") },
          {
            title: t("操作"),
            key: "op",
            render: (_: unknown, e) =>
              canOperate &&
              e.status !== "RESOLVED" && (
                <Space>
                  <Button size="small" onClick={() => claim(e)}>
                    {t("认领")}
                  </Button>
                  <Button
                    size="small"
                    type="primary"
                    onClick={() => {
                      form.resetFields();
                      setResolving(e);
                    }}
                  >
                    {t("处理")}
                  </Button>
                </Space>
              ),
          },
        ]}
      />
      <Modal open={resolving !== null} title={t("处理工单")} okText={t("确定")} cancelText={t("取消")} confirmLoading={busy} onOk={submit} onCancel={() => setResolving(null)} destroyOnHidden>
        <Typography.Paragraph type="secondary">{t("重试：让采购单回到提交或重新消费推送；换源：作废未受理的采购单并用下一个货源；关闭：写明处理说明。")}</Typography.Paragraph>
        <Form form={form} layout="vertical" preserve={false} initialValues={{ action: "RETRY" }}>
          <Form.Item label={t("动作")} name="action" rules={[{ required: true }]}>
            <Radio.Group options={Object.entries(RESOLUTION).map(([value, l]) => ({ value, label: l }))} />
          </Form.Item>
          {resolving?.type === "CANCEL_INTERCEPT" && action === "CLOSE" && (
            <Form.Item label={t("供应商侧拦截结果")} name="interceptSucceeded" rules={[{ required: true, message: t("请选择拦截结果") }]}>
              <Radio.Group
                options={[
                  { value: true, label: t("拦截成功") },
                  { value: false, label: t("拦截失败") },
                ]}
              />
            </Form.Item>
          )}
          <Form.Item label={t("处理说明")} name="note" rules={[{ required: action === "CLOSE", message: t("关闭时须填写说明") }]}>
            <Input.TextArea maxLength={500} />
          </Form.Item>
        </Form>
      </Modal>
    </>
  );
}

/** 直发发货单待办（delivery_order.supplier_issue）：交接失败可重新交接；其他在别处处理后标记已处理。 */
function DeliveryIssues({ canOperate }: { canOperate: boolean }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [issue, setIssue] = useState<string>();
  const [resolving, setResolving] = useState<DeliveryIssue | null>(null);
  const [note, setNote] = useState("");
  const list = useQuery({ meta: { silentError: true }, queryKey: ["supply-delivery-issues", issue], queryFn: () => supplyApi.deliveryIssues(issue) });
  const refresh = () => qc.invalidateQueries({ queryKey: ["supply-delivery-issues"] });
  const run = async (fn: () => Promise<unknown>, ok: string) => {
    try {
      await fn();
      message.success(ok);
      setResolving(null);
      void refresh();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
  };
  return (
    <>
      <Typography.Paragraph type="secondary">
        {t("直发发货单上的待办：交接失败、采购失败、承运商未映射、过了最晚送达仍无签收。缺货或无货源的可在订单上取消退款，承运商未映射的先补映射。")}
      </Typography.Paragraph>
      <Select allowClear placeholder={t("全部待办")} style={{ width: 200, marginBottom: 12 }} value={issue} onChange={setIssue} options={Object.entries(DELIVERY_ISSUE).map(([value, l]) => ({ value, label: l }))} />
      {list.error && <Alert type="error" showIcon message={errorMessage(list.error, t("加载失败"))} />}
      <Table<DeliveryIssue>
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 384px)" }}
        rowKey="deliveryNo"
        loading={list.isPending}
        dataSource={list.data ?? []}
        columns={[
          { title: t("发货单号"), dataIndex: "deliveryNo", render: (v: string) => <code>{v}</code> },
          { title: t("订单号"), dataIndex: "orderNo" },
          { title: t("待办"), dataIndex: "issue", render: (v: string) => <Tag color="orange">{codeText(DELIVERY_ISSUE, v)}</Tag> },
          { title: t("采购单号"), dataIndex: "supplierPoNo", render: (v?: string) => v ?? "-" },
          { title: t("交接次数"), dataIndex: "handoffAttempts" },
          { title: t("发货单状态"), dataIndex: "status" },
          { title: t("最晚发货"), dataIndex: "currentShipBy", render: time },
          { title: t("更新时间"), dataIndex: "updatedAt", render: time },
          {
            title: t("操作"),
            key: "op",
            render: (_: unknown, d) =>
              canOperate && (
                <Space>
                  {d.issue === "HANDOFF_FAILED" && !d.supplierPoNo && (
                    <Button size="small" type="primary" onClick={() => run(() => supplyApi.retryHandoff(d.deliveryNo!), t("已重新交接"))}>
                      {t("重新交接")}
                    </Button>
                  )}
                  <Button
                    size="small"
                    onClick={() => {
                      setNote("");
                      setResolving(d);
                    }}
                  >
                    {t("标记已处理")}
                  </Button>
                </Space>
              ),
          },
        ]}
      />
      <Modal
        open={resolving !== null}
        title={t("标记已处理")}
        okText={t("确定")}
        cancelText={t("取消")}
        okButtonProps={{ disabled: !note.trim() }}
        onOk={() => resolving && run(() => supplyApi.resolveDeliveryIssue(resolving.deliveryNo!, note.trim()), t("已处理"))}
        onCancel={() => setResolving(null)}
      >
        <Input.TextArea aria-label={t("处理说明")} value={note} maxLength={500} onChange={(e) => setNote(e.target.value)} />
      </Modal>
    </>
  );
}

/**
 * 供应链 / 异常工单（平台 SPI 计划 S8 步骤 5）：供应链异常工单（认领、重试、换源、关闭并说明，动作写审计）与直发发货单待办（S6 的 supplier_issue）。
 * 处理需要 supply:operate；只读角色只能看。
 */
export function ExceptionsPage() {
  const { canOperate } = useSupplyPerms();
  return (
    <Card title={t("异常工单")}>
      <FeatureOffNotice
        items={[
          { flags: ["supply.enabled"], message: t("供应链未开启（开关 supply.enabled），时限检查与对账不运行，不会产生新工单；重试类处理要等开关打开才会执行") },
          { flags: ["supply.handoff"], message: t("直发交接未开启（开关 supply.handoff），发货单待办里的重新交接要等开关打开才会执行") },
        ]}
      />
      <Tabs
        items={[
          { key: "tickets", label: t("供应链工单"), children: <Tickets canOperate={canOperate} /> },
          { key: "deliveries", label: t("发货单待办"), children: <DeliveryIssues canOperate={canOperate} /> },
        ]}
      />
    </Card>
  );
}
