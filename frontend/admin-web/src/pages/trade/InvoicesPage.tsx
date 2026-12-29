import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError, errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Input, Modal, Popconfirm, Segmented, Space, Table, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import {
  INVOICE_STATUS,
  invoiceAdminApi,
  pendingRedRecords,
  type AdminInvoice,
  type AdminInvoiceRecord,
} from "./invoiceApi";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { hasPermission } from "../../menu";
import { pageOf, pageParam, useUrlState } from "../../ui/useUrlState";
import { formatSiteTime } from "../../siteTime";

const time = (v?: string) => (v ? formatSiteTime(v) : "—");
const money = (m?: { amount?: string | number; currency?: unknown }) =>
  m?.amount !== undefined
    ? `${String(m.amount)} ${typeof m.currency === "string" ? m.currency : ""}`.trim()
    : "—";

/** 地址栏参数：状态页签（缺省待人工处理）、子单号、页码。 */
const URL_DEFAULTS = { status: "FAILED", orderNo: undefined, page: undefined };

/**
 * 交易 · 电子发票（中国站，C4-2d1，cn-#46）：缺省列出待人工处理（FAILED）的开票申请，可重试；服务商不支持红冲时（RED_MANUAL）
 * 在服务商后台红冲后回填红票号码，之后系统按剩余金额重开。抬头与税号由接口掩码。查看用 trade:order:read，操作要 trade:order:operate。
 */
export function InvoicesPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  // 状态、子单号、页码在地址栏（刷新、发链接不丢；外部 review 2026-12-19）
  const [q, setQ] = useUrlState(URL_DEFAULTS);
  const status = q.status ?? "FAILED";
  const orderNo = q.orderNo ?? "";
  const page = pageOf(q.page);
  const [red, setRed] = useState<AdminInvoiceRecord>();
  const canOperate = hasPermission(
    "trade:order:operate",
    new Set(useStaffSession().data?.permissions ?? []),
  );
  const list = useQuery({ meta: { silentError: true },
    queryKey: ["admin-invoices", status, orderNo],
    queryFn: () =>
      invoiceAdminApi.list(orderNo ? "ALL" : status, orderNo || undefined),
    retry: false,
  });
  const disabled =
    list.error instanceof ApiError && list.error.code === "INVOICE_DISABLED";
  const retry = async (v: AdminInvoice) => {
    try {
      const r = await invoiceAdminApi.retry(v.orderNo ?? "");
      message.success(
        t("已重新提交，当前状态：{{status}}", {
          status: INVOICE_STATUS[r.status ?? ""]?.label ?? r.status,
        }),
      );
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
    await qc.invalidateQueries({ queryKey: ["admin-invoices"] });
  };
  return (
    <Card title={t("电子发票")}>
      <Space direction="vertical" style={{ width: "100%" }}>
        <Space wrap>
          <Segmented
            aria-label={t("状态")}
            value={status}
            onChange={(v) => setQ({ status: String(v), page: undefined })}
            options={[
              { value: "FAILED", label: t("待人工处理") },
              { value: "RED_MANUAL", label: t("待人工红冲") },
              { value: "ISSUING", label: t("开具中") },
              { value: "ALL", label: t("全部") },
            ]}
          />
          <Input.Search
            aria-label={t("子单号")}
            placeholder={t("按子单号查询")}
            allowClear
            defaultValue={orderNo}
            onSearch={(v) => setQ({ orderNo: v.trim(), page: undefined })}
            style={{ width: 240 }}
          />
        </Space>
        {disabled && (
          <Alert type="info" showIcon message={t("本站点未开电子发票")} />
        )}
        {list.isError && !disabled && (
          <Alert
            type="error"
            showIcon
            message={errorMessage(list.error, t("加载失败"))}
          />
        )}
        <Table<AdminInvoice>
          rowKey="orderNo"
          loading={list.isPending}
          dataSource={disabled ? [] : list.data}
          size="middle"
          pagination={{
            current: page,
            onChange: (p) => setQ({ page: pageParam(p) }),
            pageSize: 20,
            showSizeChanger: false,
            showTotal: (n) => t("共 {{n}} 条", { n }),
          }}
          expandable={{
            expandedRowRender: (v) => (
              <Table<AdminInvoiceRecord>
                rowKey="recordNo"
                size="small"
                pagination={false}
                dataSource={v.records}
                columns={[
                  { title: t("记录号"), dataIndex: "recordNo" },
                  {
                    title: t("类型"),
                    dataIndex: "type",
                    render: (x: string) =>
                      x === "RED" ? t("红票") : t("蓝票"),
                  },
                  { title: t("状态"), dataIndex: "status" },
                  { title: t("价税合计"), dataIndex: "amount", render: money },
                  {
                    title: t("发票号码"),
                    dataIndex: "invoiceNo",
                    render: (x?: string) => x ?? "—",
                  },
                  {
                    title: t("原因代码"),
                    dataIndex: "reasonCode",
                    render: (x?: string) => x ?? "—",
                  },
                  { title: t("尝试次数"), dataIndex: "attempts" },
                  { title: t("开具时间"), dataIndex: "issuedAt", render: time },
                ]}
              />
            ),
          }}
          columns={[
            { title: t("子单号"), dataIndex: "orderNo" },
            { title: t("父单号"), dataIndex: "parentOrderNo" },
            { title: t("开票方"), dataIndex: "sellerId", render: (v?: string) => (v ? t("商家 {{id}}", { id: v }) : t("平台")) },
            {
              title: t("状态"),
              dataIndex: "status",
              render: (v: string) => (
                <Tag color={INVOICE_STATUS[v]?.color}>
                  {INVOICE_STATUS[v]?.label ?? v}
                </Tag>
              ),
            },
            {
              title: t("抬头"),
              render: (_, v) => (
                <span>
                  {v.titleName}
                  {v.company
                    ? ` · ${v.special ? t("专票") : t("单位")}`
                    : ` · ${t("个人")}`}
                </span>
              ),
            },
            {
              title: t("失败原因"),
              dataIndex: "failReason",
              render: (x?: string) => x ?? "—",
            },
            { title: t("申请时间"), dataIndex: "createdAt", render: time },
            {
              title: t("处理"),
              render: (_, v) =>
                canOperate && (
                  <Space size={4} wrap>
                    {v.status === "FAILED" && (
                      <Popconfirm
                        title={t("重新提交开票？")}
                        description={t("将按原申请向开票服务商重新提交子单 {{orderNo}} 的发票。", { orderNo: v.orderNo ?? "" })}
                        okText={t("确认重试")}
                        onConfirm={() => retry(v)}
                      >
                        <Button size="small">{t("重试")}</Button>
                      </Popconfirm>
                    )}
                    {!v.sellerId && pendingRedRecords(v).map((r) => (
                      <Button
                        key={r.recordNo}
                        size="small"
                        onClick={() => setRed(r)}
                      >
                        {t("回填红票号码")}
                      </Button>
                    ))}
                  </Space>
                ),
            },
          ]}
        />
      </Space>
      {red && <ManualRedModal record={red} onClose={() => setRed(undefined)} />}
    </Card>
  );
}

const MANUAL_RED_HINT = t("服务商不支持接口红冲：请先在服务商后台对原蓝票红冲，再把红票号码填在这里。操作记审计。");

function ManualRedModal({
  record,
  onClose,
}: {
  record: AdminInvoiceRecord;
  onClose: () => void;
}) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [no, setNo] = useState("");
  const [saving, setSaving] = useState(false);
  const submit = async () => {
    setSaving(true);
    try {
      await invoiceAdminApi.manualRed(record.recordNo ?? "", no.trim());
      message.success(t("已回填，系统将按剩余金额重开"));
      await qc.invalidateQueries({ queryKey: ["admin-invoices"] });
      onClose();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    } finally {
      setSaving(false);
    }
  };
  return (
    <Modal
      open
      title={t("回填红票号码：{{recordNo}}", { recordNo: record.recordNo })}
      okText={t("确认")}
      okButtonProps={{ disabled: !no.trim() }}
      confirmLoading={saving}
      onOk={submit}
      onCancel={onClose}
    >
      <Typography.Paragraph type="secondary">
        {MANUAL_RED_HINT}
      </Typography.Paragraph>
      <Input
        aria-label={t("红票号码")}
        value={no}
        onChange={(e) => setNo(e.target.value)}
      />
    </Modal>
  );
}
