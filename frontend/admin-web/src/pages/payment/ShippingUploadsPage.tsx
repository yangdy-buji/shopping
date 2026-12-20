import { useQuery, useQueryClient } from "@tanstack/react-query";
import {
  errorMessage,
  request,
  type AdminComponents,
} from "@yuanyuan/api-client";
import { Alert, App, Card, Segmented, Space, Table, Tag } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { useStaffSession } from "../../session";
import { hasPermission } from "../../menu";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

export type ShippingUpload = AdminComponents["schemas"]["ShippingUploadView"];

const base = "/api/admin/v1/payment/shipping-uploads";
export const shippingUploadApi = {
  list: (status: string) =>
    request<ShippingUpload[]>(
      `${base}?status=${encodeURIComponent(status)}&limit=200`,
    ),
  retry: (txnNo: string) =>
    request<ShippingUpload>(`${base}/${encodeURIComponent(txnNo)}/retry`, {
      method: "POST",
    }),
};

const STATUS: Record<string, { label: string; color: string }> = {
  PENDING: { label: t("待上传"), color: "processing" },
  UPLOADED: { label: t("已上传"), color: "success" },
  FAILED: { label: t("失败"), color: "red" },
};
const time = (v?: string) => (v ? formatSiteTime(v) : "—");

/**
 * 支付 · 小程序发货信息上传（中国站 C3-3d 接口，后台页 C4-2d1，cn-#46）：缺省列出重试用完仍失败的记录，修好快递编码映射或小程序配置后重新上传。
 * 查看用 payment:read；重新上传要 payment:refund:exception（与退款异常同一处理权限）。
 */
export function ShippingUploadsPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const canRetry = hasPermission(
    "payment:refund:exception",
    new Set(useStaffSession().data?.permissions ?? []),
  );
  const [status, setStatus] = useState("FAILED");
  const list = useQuery({ meta: { silentError: true },
    queryKey: ["shipping-uploads", status],
    queryFn: () => shippingUploadApi.list(status),
  });
  const retry = async (r: ShippingUpload) => {
    try {
      const v = await shippingUploadApi.retry(r.txnNo ?? "");
      message.success(
        t("已重新上传，当前状态：{{status}}", {
          status: STATUS[v.status ?? ""]?.label ?? v.status,
        }),
      );
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    }
    await qc.invalidateQueries({ queryKey: ["shipping-uploads"] });
  };
  return (
    <Card title={t("小程序发货信息上传")}>
      <Space direction="vertical" style={{ width: "100%" }}>
        <Segmented
          aria-label={t("状态")}
          value={status}
          onChange={(v) => setStatus(String(v))}
          options={[
            { value: "FAILED", label: t("失败") },
            { value: "PENDING", label: t("待上传") },
            { value: "UPLOADED", label: t("已上传") },
            { value: "ALL", label: t("全部") },
          ]}
        />
        {list.isError && (
          <Alert
            type="error"
            showIcon
            message={errorMessage(list.error, t("加载失败"))}
          />
        )}
        <Table<ShippingUpload>
          rowKey="txnNo"
          loading={list.isPending}
          dataSource={list.data}
          size="middle"
          pagination={{
            pageSize: 20,
            showSizeChanger: false,
            showTotal: (n) => t("共 {{n}} 条", { n }),
          }}
          columns={[
            { title: t("父单号"), dataIndex: "parentOrderNo" },
            { title: t("支付流水"), dataIndex: "txnNo" },
            {
              title: t("状态"),
              dataIndex: "status",
              render: (v: string) => (
                <Tag color={STATUS[v]?.color}>{STATUS[v]?.label ?? v}</Tag>
              ),
            },
            { title: t("包裹数"), dataIndex: "packageCount" },
            { title: t("尝试次数"), dataIndex: "attempts" },
            {
              title: t("最近错误"),
              render: (_, r) =>
                r.lastCode ? `${r.lastCode} ${r.lastMessage ?? ""}` : "—",
            },
            { title: t("下次重试"), dataIndex: "nextRetryAt", render: time },
            { title: t("上传时间"), dataIndex: "uploadedAt", render: time },
            {
              title: t("处理"),
              render: (_, r) =>
                r.status === "FAILED" && canRetry ? (
                  <Button size="small" onClick={() => retry(r)}>
                    {t("重新上传")}
                  </Button>
                ) : null,
            },
          ]}
        />
      </Space>
    </Card>
  );
}
