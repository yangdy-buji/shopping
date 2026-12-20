import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { Alert, App, Card, Modal, Popconfirm, Space, Table, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { useStaffSession } from "../../session";
import { t } from "../../i18n";
import { RuleSetEditor } from "./RuleSetEditor";
import { formatSiteTime } from "../../siteTime";

type S = AdminComponents["schemas"];
type RuleSet = S["RuleSetItem"];

const base = "/api/admin/v1/listing/rule-sets";

const STATUS: Record<string, { label: string; color: string }> = {
  DRAFT: { label: t("草稿"), color: "default" },
  PENDING_REVIEW: { label: t("待复核"), color: "gold" },
  PUBLISHED: { label: t("已发布"), color: "green" },
  SUPERSEDED: { label: t("已被替代"), color: "default" },
  REJECTED: { label: t("已驳回"), color: "red" },
};

/**
 * 合规规则库（管理后台 #5）：违禁词、类目必备警示、配送限制默认值，整体按版本发布；发布人 ≠ 复核人（后端同样校验）。
 * 规则内容用结构化表单编辑（RuleSetEditor，变更 iteration-5 #797），提交格式仍是 rules、capsAllowed、categoryWarnings、shipDefaults。
 */
export function RulesPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const session = useStaffSession();
  const me = session.data?.staffId;
  const [editing, setEditing] = useState<RuleSet>();
  const [saving, setSaving] = useState(false);
  const list = useQuery({ queryKey: ["rule-sets"], queryFn: () => request<RuleSet[]>(base) });
  const run = async (work: () => Promise<unknown>) => {
    try {
      await work();
      message.success(t("已保存"));
      qc.invalidateQueries({ queryKey: ["rule-sets"] });
      return true;
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
      return false;
    }
  };
  const action = (r: RuleSet, path: string, note?: string) =>
    run(() => request(`${base}/${r.id}/${path}`, { method: "POST", body: { expectedVersion: r.version, note } }));

  return (
    <Card
      title={t("合规规则库")}
      extra={
        <Button type="primary" onClick={() => run(() => request(base, { method: "POST", body: {} }))}>
          {t("从当前版本新建草稿")}</Button>
      }
    >
      <Space direction="vertical" style={{ width: "100%" }} size="middle">
        <Alert
          type="info"
          showIcon
          message={t("发布后 30 秒内在发品校验生效；巡检每天跑一轮，也可在“商品巡检”页立即执行。类目必备警示只增不减，已有类目的要求不会被放宽。")}
        />
        <Table<RuleSet>
          rowKey="id"
          size="middle"
          sticky={{ offsetHeader: 56 }}
          scroll={{ x: 1000, y: "calc(100vh - 380px)" }}
          loading={list.isPending}
          dataSource={list.data}
          pagination={false}
          columns={[
            { title: t("版本"), dataIndex: "ruleVersion", width: 80, render: (v: number) => `v${v}` },
            {
              title: t("状态"),
              dataIndex: "status",
              width: 100,
              render: (s: string) => <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag>,
            },
            { title: t("规则数"), width: 90, align: "right", render: (_, r) => r.content?.rules?.length ?? 0 },
            { title: t("必备警示"), width: 90, align: "right", render: (_, r) => r.content?.categoryWarnings?.length ?? 0 },
            { title: t("配送默认值"), width: 100, align: "right", render: (_, r) => r.content?.shipDefaults?.length ?? 0 },
            { title: t("备注"), dataIndex: "note", ellipsis: true, render: (v?: string) => v || "—" },
            { title: t("发布时间"), dataIndex: "publishedAt", width: 170, render: (v?: string) => (v ? formatSiteTime(v) : "—") },
            {
              title: t("操作"),
              width: 180,
              fixed: "right",
              render: (_, r) => (
                <Space size={0}>
                  {r.status === "DRAFT" && (
                    <>
                      <Button type="link" size="small" onClick={() => setEditing(r)}>
                        {t("编辑")}</Button>
                      <Button type="link" size="small" onClick={() => action(r, "submit")}>
                        {t("提交复核")}</Button>
                    </>
                  )}
                  {r.status === "PENDING_REVIEW" && (
                    <>
                      <Button
                        size="small"
                        type="link"
                        disabled={r.submittedBy === me || r.createdBy === me}
                        title={t("编辑人与提交人不能复核")}
                        onClick={() => action(r, "approve")}
                      >
                        {t("复核发布")}</Button>
                      <Popconfirm
                        title={t("驳回这个版本？")}
                        description={t("驳回后不能再发布，需从当前版本重新新建草稿。")}
                        onConfirm={() => action(r, "reject")}
                      >
                        <Button type="link" size="small" danger>
                          {t("驳回")}</Button>
                      </Popconfirm>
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
        title={t("编辑草稿 v{{value}}", { value: editing?.ruleVersion ?? "" })}
        open={!!editing}
        width={1100}
        footer={null}
        destroyOnHidden
        onCancel={() => setEditing(undefined)}
      >
        {editing && (
          <RuleSetEditor
            key={editing.id}
            content={editing.content}
            note={editing.note}
            saving={saving}
            onSave={async (content, note) => {
              setSaving(true);
              const ok = await run(() =>
                request(`${base}/${editing.id}`, {
                  method: "PUT",
                  body: { content, note, expectedVersion: editing.version },
                }),
              );
              setSaving(false);
              if (ok) setEditing(undefined);
            }}
          />
        )}
      </Modal>
    </Card>
  );
}
