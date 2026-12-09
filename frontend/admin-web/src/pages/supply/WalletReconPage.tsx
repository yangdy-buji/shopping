import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, Modal, Radio, Space, Table, Tag } from "antd";
import { useState } from "react";
import { codeText, label } from "../../dict";
import { FeatureOffNotice } from "../../featureFlags";
import { t } from "../../i18n";
import { DIFF_STATUS, DIFF_TYPE, type ReconDiff, type SupplierWallet, money, supplyApi, time } from "./supplyApi";

/**
 * 供应链 / 资金对账（平台 SPI 计划 S9 步骤 5–6，权限 supply:finance）：各供应商钱包的余额、近 7 天日均扣款、水位与可用天数；余额流水与采购实付、
 * 索赔退款的对账差异（跨日先待次日复核），财务标记已解决或忽略（说明必填）。
 */
export function WalletReconPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [status, setStatus] = useState("");
  const [resolving, setResolving] = useState<ReconDiff | null>(null);
  const [busy, setBusy] = useState(false);
  const [form] = Form.useForm();
  const wallets = useQuery({ meta: { silentError: true }, queryKey: ["supply-wallets"], queryFn: supplyApi.wallets });
  const diffs = useQuery({ meta: { silentError: true }, queryKey: ["supply-recon-diffs", status], queryFn: () => supplyApi.reconDiffs(status || undefined) });

  const resolve = async () => {
    if (!resolving) return;
    const v = await form.validateFields();
    setBusy(true);
    try {
      await supplyApi.resolveDiff(resolving, v.outcome, v.note);
      message.success(t("已处理"));
      setResolving(null);
      void qc.invalidateQueries({ queryKey: ["supply-recon-diffs"] });
      void qc.invalidateQueries({ queryKey: ["supply-wallets"] });
    } catch (err) {
      message.error(errorMessage(err, t("操作失败")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Space direction="vertical" size="middle" style={{ width: "100%" }}>
      <FeatureOffNotice
        items={[
          { flags: ["supply.enabled", "supply.wallet-recon"], message: t("资金对账未开启（开关 supply.enabled、supply.wallet-recon），余额与流水不再更新、不出新差异；已有差异仍可处理") },
        ]}
      />
      <Card title={t("供应商余额")}>
        {wallets.error && <Alert type="error" showIcon message={errorMessage(wallets.error, t("加载失败"))} />}
        <Table<SupplierWallet>
          rowKey="connectionId"
          size="small"
          loading={wallets.isPending}
          dataSource={wallets.data ?? []}
          scroll={{ x: true }}
          pagination={false}
          columns={[
            { title: t("供应商"), dataIndex: "supplierName" },
            { title: t("连接"), dataIndex: "connectionId", render: (v: string) => <code>{v}</code> },
            { title: t("可用余额"), dataIndex: "available", render: (m) => money(m) },
            { title: t("近 7 天日均扣款"), dataIndex: "avgDailySpend", render: (m) => money(m) },
            { title: t("水位"), dataIndex: "lowWatermark", render: (m) => money(m) },
            {
              title: t("可用天数"),
              key: "days",
              render: (_: unknown, w) => (w.daysLeft == null ? "-" : <Tag color={w.low ? "red" : "green"}>{Number(w.daysLeft).toFixed(1)}</Tag>),
            },
            { title: t("最近扣款"), dataIndex: "lastPaymentAt", render: (v: string) => time(v) },
            { title: t("余额时间"), dataIndex: "observedAt", render: (v: string) => time(v) },
            { title: t("未结差异"), dataIndex: "openDiffs" },
          ]}
        />
      </Card>
      <Card title={t("对账差异")}>
        <Space style={{ marginBottom: 12 }} wrap>
          <Radio.Group
            value={status}
            onChange={(e) => setStatus(e.target.value)}
            optionType="button"
            options={[{ value: "", label: t("未结") }, ...Object.entries(DIFF_STATUS).map(([value, l]) => ({ value, label: l }))]}
          />
        </Space>
        {diffs.error && <Alert type="error" showIcon message={errorMessage(diffs.error, t("加载失败"))} />}
        <Table<ReconDiff>
          size="middle"
          sticky={{ offsetHeader: 56 }}
          scroll={{ x: "max-content", y: "calc(100vh - 384px)" }}
          rowKey="id"
          loading={diffs.isPending}
          dataSource={diffs.data ?? []}
          columns={[
            { title: t("业务日"), dataIndex: "businessDay" },
            { title: t("连接"), dataIndex: "connectionId", render: (v: string) => <code>{v}</code> },
            { title: t("差异"), dataIndex: "diffType", render: (v: string) => codeText(DIFF_TYPE, v) },
            { title: t("对象"), key: "ref", render: (_: unknown, d) => <code>{`${d.refType}:${d.refId}`}</code> },
            { title: t("本地金额"), dataIndex: "expected", render: (m) => money(m) },
            { title: t("流水金额"), dataIndex: "actual", render: (m) => money(m) },
            { title: t("状态"), dataIndex: "status", render: (v: string) => <Tag>{label(DIFF_STATUS, v)}</Tag> },
            { title: t("说明"), dataIndex: "note", render: (v?: string) => v ?? "-" },
            {
              title: t("操作"),
              key: "ops",
              render: (_: unknown, d) =>
                (d.status === "OPEN" || d.status === "PENDING_NEXT_DAY") && (
                  <Button size="small" onClick={() => { form.resetFields(); form.setFieldsValue({ outcome: "RESOLVED" }); setResolving(d); }}>
                    {t("处理")}
                  </Button>
                ),
            },
          ]}
        />
      </Card>
      <Modal open={!!resolving} title={t("处理对账差异")} onCancel={() => setResolving(null)} onOk={resolve} okText={t("确定")} cancelText={t("取消")} confirmLoading={busy} destroyOnHidden>
        <Form form={form} layout="vertical">
          <Form.Item name="outcome" label={t("结果")} rules={[{ required: true }]}>
            <Radio.Group options={[{ value: "RESOLVED", label: label(DIFF_STATUS, "RESOLVED") }, { value: "IGNORED", label: label(DIFF_STATUS, "IGNORED") }]} />
          </Form.Item>
          <Form.Item name="note" label={t("说明")} rules={[{ required: true, max: 500 }]}>
            <Input.TextArea rows={3} />
          </Form.Item>
        </Form>
      </Modal>
    </Space>
  );
}
