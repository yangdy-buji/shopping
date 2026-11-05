import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, Modal, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { useStaffSession } from "../../session";

type S = AdminComponents["schemas"];
type RuleSet = S["RuleSetItem"];

const base = "/api/admin/v1/listing/rule-sets";

const STATUS: Record<string, { label: string; color: string }> = {
  DRAFT: { label: "草稿", color: "default" },
  PENDING_REVIEW: { label: "待复核", color: "gold" },
  PUBLISHED: { label: "已发布", color: "green" },
  SUPERSEDED: { label: "已被替代", color: "default" },
  REJECTED: { label: "已驳回", color: "red" },
};

/**
 * 合规规则库（管理后台 #5）：违禁词、类目必备警示、配送限制默认值，整体按版本发布；发布人 ≠ 复核人（后端同样校验）。
 * 规则内容以 JSON 编辑：rules（code、kind、matchType、pattern）、capsAllowed、categoryWarnings、shipDefaults。
 */
export function RulesPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const session = useStaffSession();
  const me = session.data?.staffId;
  const [editing, setEditing] = useState<RuleSet>();
  const list = useQuery({ queryKey: ["rule-sets"], queryFn: () => request<RuleSet[]>(base) });
  const run = async (work: () => Promise<unknown>) => {
    try {
      await work();
      message.success("已保存");
      qc.invalidateQueries({ queryKey: ["rule-sets"] });
      return true;
    } catch (e) {
      message.error(errorMessage(e, "操作失败"));
      return false;
    }
  };
  const action = (r: RuleSet, path: string, note?: string) =>
    run(() => request(`${base}/${r.id}/${path}`, { method: "POST", body: { expectedVersion: r.version, note } }));

  return (
    <Card
      title="合规规则库"
      extra={
        <Button type="primary" onClick={() => run(() => request(base, { method: "POST", body: {} }))}>
          从当前版本新建草稿
        </Button>
      }
    >
      <Space direction="vertical" style={{ width: "100%" }} size="middle">
        <Alert
          type="info"
          showIcon
          message="发布后 30 秒内在发品校验生效；巡检每天跑一轮，也可在“商品巡检”页立即执行。类目必备警示只增不减，已有类目的要求不会被放宽。"
        />
        <Table<RuleSet>
          rowKey="id"
          size="small"
          loading={list.isPending}
          dataSource={list.data}
          pagination={false}
          columns={[
            { title: "版本", dataIndex: "ruleVersion" },
            {
              title: "状态",
              dataIndex: "status",
              render: (s: string) => <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag>,
            },
            { title: "规则数", render: (_, r) => r.content?.rules?.length ?? 0 },
            { title: "必备警示", render: (_, r) => r.content?.categoryWarnings?.length ?? 0 },
            { title: "配送默认值", render: (_, r) => r.content?.shipDefaults?.length ?? 0 },
            { title: "备注", dataIndex: "note", render: (v?: string) => v || "—" },
            { title: "发布时间", dataIndex: "publishedAt", render: (v?: string) => (v ? new Date(v).toLocaleString("zh-CN") : "—") },
            {
              title: "操作",
              render: (_, r) => (
                <Space wrap>
                  {r.status === "DRAFT" && (
                    <>
                      <Button size="small" onClick={() => setEditing(r)}>
                        编辑
                      </Button>
                      <Button size="small" onClick={() => action(r, "submit")}>
                        提交复核
                      </Button>
                    </>
                  )}
                  {r.status === "PENDING_REVIEW" && (
                    <>
                      <Button
                        size="small"
                        type="primary"
                        disabled={r.submittedBy === me || r.createdBy === me}
                        title="编辑人与提交人不能复核"
                        onClick={() => action(r, "approve")}
                      >
                        复核发布
                      </Button>
                      <Button size="small" danger onClick={() => action(r, "reject")}>
                        驳回
                      </Button>
                    </>
                  )}
                  {r.status !== "DRAFT" && r.status !== "PENDING_REVIEW" && (
                    <Typography.Text type="secondary">—</Typography.Text>
                  )}
                </Space>
              ),
            },
          ]}
        />
      </Space>
      <Modal
        title={`编辑草稿 v${editing?.ruleVersion ?? ""}`}
        open={!!editing}
        width={800}
        footer={null}
        destroyOnHidden
        onCancel={() => setEditing(undefined)}
      >
        <Form<{ content: string; note?: string }>
          layout="vertical"
          initialValues={{ content: JSON.stringify(editing?.content ?? {}, null, 2), note: editing?.note }}
          onFinish={async (v) => {
            let content: unknown;
            try {
              content = JSON.parse(v.content);
            } catch {
              message.error("内容不是合法的 JSON");
              return;
            }
            const ok = await run(() =>
              request(`${base}/${editing!.id}`, {
                method: "PUT",
                body: { content, note: v.note, expectedVersion: editing!.version },
              }),
            );
            if (ok) setEditing(undefined);
          }}
        >
          <Form.Item name="content" label="规则内容（JSON）" rules={[{ required: true, message: "请输入内容" }]}>
            <Input.TextArea aria-label="规则内容" rows={18} style={{ fontFamily: "monospace" }} />
          </Form.Item>
          <Form.Item name="note" label="备注">
            <Input aria-label="备注" />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            保存
          </Button>
        </Form>
      </Modal>
    </Card>
  );
}
