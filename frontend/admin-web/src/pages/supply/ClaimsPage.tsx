import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, InputNumber, Modal, Radio, Select, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { codeText, label } from "../../dict";
import { FeatureOffNotice, useFlagsOff } from "../../featureFlags";
import { t } from "../../i18n";
import { CLAIM_STATUS, CLAIM_TYPE, SETTLEMENT_TYPE, type SupplyClaim, money, supplyApi, time, useSupplyPerms } from "./supplyApi";

const soon = (s?: string | null) => !!s && new Date(s).getTime() - Date.now() < 5 * 24 * 3600 * 1000;

/**
 * 供应链 / 供应商索赔（平台 SPI 计划 S9 步骤 1）：S6 建的草稿在这里提交给供应商（金额不超过可赔上限），没有索赔端口的供应商改为线下登记结果；
 * 已提交的可取消、回复追问。跟踪与结算由后台任务完成。
 */
export function ClaimsPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const { canOperate } = useSupplyPerms();
  const off = useFlagsOff("supply.enabled", "supply.claims");
  const [status, setStatus] = useState("DRAFT");
  const [submitting, setSubmitting] = useState<SupplyClaim | null>(null);
  const [offline, setOffline] = useState<SupplyClaim | null>(null);
  const [busy, setBusy] = useState(false);
  const [form] = Form.useForm();
  const [offlineForm] = Form.useForm();
  const list = useQuery({ meta: { silentError: true }, queryKey: ["supply-claims", status], queryFn: () => supplyApi.claims(status || undefined) });
  const refresh = () => qc.invalidateQueries({ queryKey: ["supply-claims"] });

  const run = async (fn: () => Promise<unknown>, ok: string, done?: () => void) => {
    setBusy(true);
    try {
      await fn();
      message.success(ok);
      done?.();
      void refresh();
    } catch (err) {
      message.error(errorMessage(err, t("操作失败")));
    } finally {
      setBusy(false);
    }
  };

  const submit = async () => {
    if (!submitting) return;
    const v = await form.validateFields();
    const urls = String(v.evidence ?? "")
      .split(/\s+/)
      .map((s: string) => s.trim())
      .filter(Boolean);
    await run(
      () =>
        supplyApi.submitClaim(submitting.claimNo!, {
          type: v.type,
          amount: v.amount == null ? undefined : Number(v.amount).toFixed(2),
          description: v.description,
          evidenceUrls: urls,
        }),
      t("已提交"),
      () => setSubmitting(null),
    );
  };

  const record = async () => {
    if (!offline) return;
    const v = await offlineForm.validateFields();
    await run(
      () =>
        supplyApi.offlineClaim(offline.claimNo!, {
          approved: v.approved,
          amount: v.approved && v.amount != null ? Number(v.amount).toFixed(2) : undefined,
          note: v.note,
        }),
      t("已登记"),
      () => setOffline(null),
    );
  };

  return (
    <Card title={t("供应商索赔")}>
      <FeatureOffNotice items={[{ flags: ["supply.enabled", "supply.claims"], message: t("供应商索赔未开启（开关 supply.enabled、supply.claims），提交、登记线下结果与取消不可用，本页只读") }]} />
      <Space style={{ marginBottom: 12 }} wrap>
        <Radio.Group
          value={status}
          onChange={(e) => setStatus(e.target.value)}
          optionType="button"
          options={[{ value: "", label: t("全部") }, ...Object.entries(CLAIM_STATUS).map(([value, l]) => ({ value, label: l }))]}
        />
      </Space>
      {list.error && <Alert type="error" showIcon message={errorMessage(list.error, t("加载失败"))} />}
      <Table<SupplyClaim>
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 324px)" }}
        rowKey="claimNo"
        loading={list.isPending}
        dataSource={list.data ?? []}
        columns={[
          { title: t("索赔单号"), dataIndex: "claimNo", render: (v: string) => <code>{v}</code> },
          { title: t("供应商"), dataIndex: "supplierName" },
          { title: t("采购单"), dataIndex: "poNo", render: (v: string) => <code>{v}</code> },
          { title: t("类型"), dataIndex: "type", render: (v: string) => label(CLAIM_TYPE, v) },
          { title: t("原因"), dataIndex: "reasonCode", render: (v: string) => <code>{v}</code> },
          { title: t("状态"), dataIndex: "status", render: (v: string) => <Tag>{codeText(CLAIM_STATUS, v)}</Tag> },
          { title: t("可赔上限"), dataIndex: "maxAmount", render: (m) => money(m) },
          { title: t("请求 / 赔付"), key: "amounts", render: (_: unknown, c) => `${money(c.requestedAmount)} / ${money(c.settledAmount)}` },
          { title: t("结算"), dataIndex: "settlementType", render: (v?: string) => (v ? label(SETTLEMENT_TYPE, v) : "-") },
          {
            title: t("提交截止"),
            dataIndex: "deadlineAt",
            render: (v: string | null, c) => (c.status === "DRAFT" && soon(v) ? <Typography.Text type="danger">{time(v)}</Typography.Text> : time(v)),
          },
          {
            title: t("操作"),
            key: "ops",
            render: (_: unknown, c) =>
              canOperate && (
                <Space>
                  {c.status === "DRAFT" && c.supportsClaims && (
                    <Button size="small" type="primary" disabled={off} onClick={() => { form.resetFields(); form.setFieldsValue({ type: c.type }); setSubmitting(c); }}>
                      {t("提交索赔")}
                    </Button>
                  )}
                  {(c.status === "DRAFT" || c.status === "SUBMITTED") && !c.supportsClaims && !c.extClaimId && (
                    <Button size="small" disabled={off} onClick={() => { offlineForm.resetFields(); offlineForm.setFieldsValue({ approved: true }); setOffline(c); }}>
                      {t("登记线下结果")}
                    </Button>
                  )}
                  {(c.status === "DRAFT" || c.status === "SUBMITTED" || c.status === "PROCESSING") && (
                    <Button size="small" danger disabled={busy || off} onClick={() => run(() => supplyApi.cancelClaim(c.claimNo!), t("已取消"))}>
                      {t("取消")}
                    </Button>
                  )}
                </Space>
              ),
          },
        ]}
      />
      <Modal open={!!submitting} title={t("提交索赔")} onCancel={() => setSubmitting(null)} onOk={submit} okText={t("确定")} cancelText={t("取消")} confirmLoading={busy} destroyOnHidden>
        <Typography.Paragraph type="secondary">
          {t("可赔上限")} {money(submitting?.maxAmount)}
        </Typography.Paragraph>
        <Form form={form} name="claimSubmit" layout="vertical">
          <Form.Item name="type" label={t("类型")} rules={[{ required: true }]}>
            <Select options={[{ value: "REFUND", label: label(CLAIM_TYPE, "REFUND") }, { value: "RESHIP", label: label(CLAIM_TYPE, "RESHIP") }]} />
          </Form.Item>
          <Form.Item name="amount" label={t("请求金额（美元）")}>
            <InputNumber min={0} step={0.01} style={{ width: "100%" }} />
          </Form.Item>
          <Form.Item name="description" label={t("说明（不要写买家个人信息）")} rules={[{ required: true, max: 500 }]}>
            <Input.TextArea rows={3} />
          </Form.Item>
          <Form.Item name="evidence" label={t("证据链接（https，每行一个）")}>
            <Input.TextArea rows={2} />
          </Form.Item>
        </Form>
      </Modal>
      <Modal open={!!offline} title={t("登记线下结果")} onCancel={() => setOffline(null)} onOk={record} okText={t("确定")} cancelText={t("取消")} confirmLoading={busy} destroyOnHidden>
        <Form form={offlineForm} name="claimOffline" layout="vertical">
          <Form.Item name="approved" label={t("供应商结果")} rules={[{ required: true }]}>
            <Radio.Group options={[{ value: true, label: t("同意赔付") }, { value: false, label: t("驳回") }]} />
          </Form.Item>
          <Form.Item name="amount" label={t("赔付金额（美元）")}>
            <InputNumber min={0} step={0.01} style={{ width: "100%" }} />
          </Form.Item>
          <Form.Item name="note" label={t("说明")} rules={[{ required: true, max: 500 }]}>
            <Input.TextArea rows={3} />
          </Form.Item>
        </Form>
      </Modal>
    </Card>
  );
}
