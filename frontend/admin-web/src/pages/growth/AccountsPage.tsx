import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Form, Input, InputNumber, Modal, Select, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { type Account, PLATFORMS, growthApi } from "./growthApi";
import { platformLabel, time } from "./labels";

type FormValues = { platform: string; handle: string; displayName?: string; dailyCap?: number; status: string };

/**
 * 营销与导购 / 社媒账号（平台 SPI 计划 G2）：官方社媒账号；新账号预热期内（sys_config growth.account.warmup-days，缺省 21 天）
 * 只允许人工发。OAuth 授权与令牌在 G3。改动需 growth:account（敏感，写审计）。
 */
export function AccountsPage() {
  const qc = useQueryClient();
  const { message } = App.useApp();
  const { data: session } = useStaffSession();
  const perms = new Set(session?.permissions ?? []);
  const canEdit = perms.has("*") || perms.has("growth:account");
  const status = useQuery({ queryKey: ["growth-status"], queryFn: growthApi.status });
  const list = useQuery({ queryKey: ["growth-accounts"], queryFn: growthApi.accounts });
  const [editing, setEditing] = useState<Account | "new" | null>(null);
  const [form] = Form.useForm<FormValues>();
  const enabled = status.data?.enabled ?? false;
  const open = (a: Account | "new") => {
    setEditing(a);
    form.setFieldsValue(
      a === "new"
        ? { platform: "PINTEREST", handle: "", displayName: "", dailyCap: 3, status: "ACTIVE" }
        : { platform: a.platform, handle: a.handle, displayName: a.displayName ?? "", dailyCap: a.dailyCap, status: a.status },
    );
  };
  const save = async () => {
    const v = await form.validateFields();
    try {
      if (editing === "new") await growthApi.createAccount(v);
      else if (editing) await growthApi.updateAccount(editing.accountId, { ...v, version: editing.version });
      setEditing(null);
      await qc.invalidateQueries({ queryKey: ["growth-accounts"] });
      message.success(t("已保存"));
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    }
  };
  return (
    <Space direction="vertical" size="middle" style={{ width: "100%" }}>
      <Typography.Title level={4} style={{ margin: 0 }}>
        {t("社媒账号")}
      </Typography.Title>
      {status.data && !enabled ? (
        <Alert type="info" showIcon message={t("社媒帖子功能未开启（开关 growth.enabled），当前只读。")} />
      ) : null}
      {canEdit ? (
        <Button type="primary" disabled={!enabled} onClick={() => open("new")} style={{ alignSelf: "flex-start" }}>
          {t("添加账号")}
        </Button>
      ) : null}
      <Table<Account>
        rowKey="accountId"
        loading={list.isLoading}
        dataSource={list.data ?? []}
        pagination={false}
        columns={[
          { title: t("平台"), dataIndex: "platform", render: platformLabel },
          { title: t("账号"), dataIndex: "handle", render: (h: string) => `@${h}` },
          { title: t("名称"), dataIndex: "displayName" },
          { title: t("每日上限"), dataIndex: "dailyCap" },
          {
            title: t("状态"),
            dataIndex: "status",
            render: (s: string, r) => (
              <Space>
                <Tag color={s === "ACTIVE" ? "green" : "default"}>{s === "ACTIVE" ? t("启用") : t("停用")}</Tag>
                {r.warmingUp ? <Tag color="gold">{t("预热期")}</Tag> : null}
              </Space>
            ),
          },
          { title: t("预热截止"), dataIndex: "warmupUntil", render: time },
          {
            title: t("操作"),
            key: "op",
            render: (_, r) =>
              canEdit ? (
                <Button size="small" disabled={!enabled} onClick={() => open(r)}>
                  {t("修改")}
                </Button>
              ) : null,
          },
        ]}
      />
      <Modal open={editing !== null} title={editing === "new" ? t("添加账号") : t("修改账号")} onCancel={() => setEditing(null)} onOk={save} destroyOnHidden>
        <Form form={form} layout="vertical">
          <Form.Item name="platform" label={t("平台")} rules={[{ required: true }]}>
            <Select disabled={editing !== "new"} options={PLATFORMS.map((p) => ({ value: p, label: platformLabel(p) }))} />
          </Form.Item>
          <Form.Item name="handle" label={t("账号名（不带 @）")} rules={[{ required: true, message: t("请填写账号名") }]}>
            <Input maxLength={64} />
          </Form.Item>
          <Form.Item name="displayName" label={t("名称")}>
            <Input maxLength={128} />
          </Form.Item>
          <Form.Item name="dailyCap" label={t("每日上限")}>
            <InputNumber min={1} max={50} />
          </Form.Item>
          <Form.Item name="status" label={t("状态")}>
            <Select
              options={[
                { value: "ACTIVE", label: t("启用") },
                { value: "DISABLED", label: t("停用") },
              ]}
            />
          </Form.Item>
        </Form>
      </Modal>
    </Space>
  );
}
