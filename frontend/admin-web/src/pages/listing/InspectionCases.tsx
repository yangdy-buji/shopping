import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { App, Button, Form, Input, Modal, Select, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { useStaffSession } from "../../session";

type S = AdminComponents["schemas"];
type Case = S["InspectionCaseItem"];
type Page = S["InspectionCasePage"];

const base = "/api/admin/v1/listing/inspection-cases";

const STATUS: Record<string, { label: string; color: string }> = {
  OPEN: { label: "待处理", color: "red" },
  DELISTED: { label: "已下架", color: "orange" },
  REJECTED: { label: "已驳回", color: "orange" },
  WHITELISTED: { label: "白名单", color: "blue" },
  CLEARED: { label: "已消除", color: "green" },
};
const ACTIONS: Record<string, string> = { delist: "下架", reject: "驳回", whitelist: "加白名单" };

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
      <Space style={{ marginBottom: 8 }}>
        <Typography.Title level={5} style={{ margin: 0 }}>
          已上架商品巡检
        </Typography.Title>
        <Select
          aria-label="案件状态"
          allowClear
          style={{ width: 140 }}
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
                message.success(`新开 ${r.opened} 个案件`);
                refresh();
              } catch (e) {
                message.error(errorMessage(e, "操作失败"));
              }
            }}
          >
            立即巡检
          </Button>
        )}
      </Space>
      <Table<Case>
        rowKey="id"
        size="small"
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={{ current: page, total: list.data?.total ?? 0, pageSize: 20, onChange: setPage }}
        columns={[
          { title: "offer", dataIndex: "offerId" },
          { title: "商品", dataIndex: "title" },
          { title: "规则版本", dataIndex: "ruleVersion" },
          {
            title: "命中",
            render: (_, r) =>
              (r.hits ?? []).map((h) => (
                <div key={`${h.ruleCode}:${h.field}:${h.matched}`}>
                  <Tag>{h.field}</Tag>
                  {h.matched} <Typography.Text type="secondary">{h.ruleCode}</Typography.Text>
                </div>
              )),
          },
          {
            title: "状态",
            dataIndex: "status",
            render: (s: string) => <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag>,
          },
          { title: "处理原因", dataIndex: "note", render: (v?: string) => v || "—" },
          {
            title: "操作",
            render: (_, r) =>
              canAct && r.status === "OPEN" ? (
                <Space>
                  {Object.entries(ACTIONS).map(([action, label]) => (
                    <Button key={action} size="small" onClick={() => setActing({ row: r, action })}>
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
              message.success("已处理");
              setActing(undefined);
              refresh();
            } catch (e) {
              message.error(errorMessage(e, "操作失败"));
            }
          }}
        >
          <Form.Item name="note" label="原因" rules={[{ required: true, message: "请填写原因" }]}>
            <Input.TextArea aria-label="处理原因" rows={3} />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            确认
          </Button>
        </Form>
      </Modal>
    </div>
  );
}
