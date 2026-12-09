import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { App, Form, Input, Modal, Select, Space, Table, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { useStaffSession } from "../../session";
import { t } from "../../i18n";

type S = AdminComponents["schemas"];
type Case = S["InspectionCaseItem"];
type Page = S["InspectionCasePage"];

const base = "/api/admin/v1/listing/inspection-cases";

const STATUS: Record<string, { label: string; color: string }> = {
  OPEN: { label: t("待处理"), color: "red" },
  DELISTED: { label: t("已下架"), color: "orange" },
  REJECTED: { label: t("已驳回"), color: "orange" },
  WHITELISTED: { label: t("白名单"), color: "blue" },
  CLEARED: { label: t("已消除"), color: "green" },
};
/** 命中位置（后端 InspectionHit.field）的中文名。 */
const HIT_FIELD: Record<string, string> = { Title: t("标题"), "Key Features": t("卖点"), Description: t("描述"), Compliance: t("合规信息") };
const ACTIONS: Record<string, string> = { delist: t("下架"), reject: t("驳回"), whitelist: t("加白名单") };

/** 已上架商品巡检案件（管理后台 #5）：命中 → 下架 / 驳回 / 白名单，都要写原因并记审计。 */
export function InspectionCases() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const session = useStaffSession();
  const perms = session.data?.permissions ?? [];
  const canAct = perms.includes("listing:inspection") || perms.includes("*");
  const [status, setStatus] = useState<string | undefined>("OPEN");
  const [page, setPage] = useState(1);
  const [acting, setActing] = useState<{ row: Case; action: string }>();
  const list = useQuery({
    queryKey: ["inspection-cases", status, page],
    queryFn: () =>
      request<Page>(`${base}?${new URLSearchParams({ ...(status ? { status } : {}), page: String(page), size: "20" })}`),
  });
  const refresh = () => qc.invalidateQueries({ queryKey: ["inspection-cases"] });
  return (
    <div>
      <Space style={{ marginBottom: 16 }}>
        <Select
          aria-label={t("案件状态")}
          allowClear
          placeholder={t("全部状态")}
          style={{ width: 200 }}
          value={status}
          onChange={(v) => {
            setPage(1);
            setStatus(v);
          }}
          options={Object.entries(STATUS).map(([value, s]) => ({ value, label: s.label }))}
        />
        {canAct && (
          <Button
            onClick={async () => {
              try {
                const r = await request<S["InspectionScanResponse"]>(`${base}/scan`, { method: "POST", body: {} });
                message.success(t("新开 {{opened}} 个案件", { opened: r.opened }));
                refresh();
              } catch (e) {
                message.error(errorMessage(e, t("操作失败")));
              }
            }}
          >
            {t("立即巡检")}</Button>
        )}
      </Space>
      <Table<Case>
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1100, y: "calc(100vh - 500px)" }}
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={{ current: page, total: list.data?.total ?? 0, pageSize: 20, onChange: setPage, showTotal: (n) => t("共 {{n}} 条", { n }) }}
        columns={[
          { title: t("商品 ID"), dataIndex: "offerId", width: 190 },
          { title: t("商品"), dataIndex: "title", width: 220, ellipsis: true },
          { title: t("规则版本"), dataIndex: "ruleVersion", width: 90, render: (v: number) => `v${v}` },
          {
            title: t("命中"),
            render: (_, r) =>
              (r.hits ?? []).map((h) => (
                <div key={`${h.ruleCode}:${h.field}:${h.matched}`}>
                  <Tag>{HIT_FIELD[h.field ?? ""] ?? h.field}</Tag>
                  {h.matched} <Typography.Text type="secondary">{h.ruleCode}</Typography.Text>
                </div>
              )),
          },
          {
            title: t("状态"),
            dataIndex: "status",
            width: 90,
            render: (s: string) => <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag>,
          },
          { title: t("处理原因"), dataIndex: "note", width: 160, ellipsis: true, render: (v?: string) => v || "—" },
          {
            title: t("操作"),
            width: 190,
            fixed: "right",
            render: (_, r) =>
              canAct && r.status === "OPEN" ? (
                <Space size={0}>
                  {Object.entries(ACTIONS).map(([action, label]) => (
                    <Button key={action} size="small" type="link" danger={action !== "whitelist"} onClick={() => setActing({ row: r, action })}>
                      {label}
                    </Button>
                  ))}
                </Space>
              ) : null,
          },
        ]}
      />
      <Modal
        title={acting ? `${ACTIONS[acting.action]}：${acting.row.title}` : ""}
        open={!!acting}
        footer={null}
        destroyOnHidden
        onCancel={() => setActing(undefined)}
      >
        <Form<{ note: string }>
          layout="vertical"
          onFinish={async (v) => {
            try {
              await request(`${base}/${acting!.row.id}/${acting!.action}`, {
                method: "POST",
                body: { expectedVersion: acting!.row.version, note: v.note },
              });
              message.success(t("已处理"));
              setActing(undefined);
              refresh();
            } catch (e) {
              message.error(errorMessage(e, t("操作失败")));
            }
          }}
        >
          <Form.Item name="note" label={t("原因")} rules={[{ required: true, message: t("请填写原因") }]}>
            <Input.TextArea aria-label={t("处理原因")} rows={3} />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {t("确认")}</Button>
        </Form>
      </Modal>
    </div>
  );
}
