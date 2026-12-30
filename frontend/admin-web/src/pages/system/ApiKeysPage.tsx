import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Checkbox, DatePicker, Input, Modal, Space, Table, Tag, Typography } from "antd";
import { Button, Form } from "../../ui/async";
import { useState } from "react";
import { adminApi, type ApiKeyItem, type CreatedApiKey } from "../../api";
import { t } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

const SCOPES = [
  { value: "listing:read", label: t("listing:read（读提交记录）") },
  { value: "listing:write", label: t("listing:write（校验与提交）") },
  { value: "listing:publish", label: t("listing:publish（审核通过后自动上架）") },
  { value: "label:print", label: t("label:print（面单打印助手，能读收件地址，只单独勾选）") },
];

const STATUS: Record<string, { label: string; color: string }> = {
  ACTIVE: { label: t("有效"), color: "green" },
  REVOKED: { label: t("已吊销"), color: "default" },
  EXPIRED: { label: t("已过期"), color: "orange" },
};

const time = (v?: string) => (v ? formatSiteTime(v) : "-");

/** 系统设置 / 发品协议 API Key：签发（明文只显示一次）、轮换（新旧并存 24 小时）与吊销。 */
export function ApiKeysPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [creating, setCreating] = useState(false);
  const [issued, setIssued] = useState<CreatedApiKey>();
  const keys = useQuery({ queryKey: ["open-api-keys"], queryFn: adminApi.apiKeys });
  const refresh = () => qc.invalidateQueries({ queryKey: ["open-api-keys"] });
  const fail = (e: unknown) => void message.error(errorMessage(e, t("操作失败")));
  const revoke = useMutation({ mutationFn: adminApi.revokeApiKey, onSuccess: refresh, onError: fail });

  return (
    <Card title={t("发品协议 API Key")} extra={<Button type="primary" onClick={() => setCreating(true)}>{t("签发 API Key")}</Button>}>
      <Typography.Paragraph type="secondary">
        {t("外部 Agent 用 Authorization: Bearer <key> 调用 /open/listing/v1。listing:publish 默认不勾选；吊销立即生效。连续 90 天未使用的 Key 会提醒创建人，确认没人用请吊销。")}</Typography.Paragraph>
      <Table<ApiKeyItem>
        rowKey="keyId"
        loading={keys.isPending}
        dataSource={keys.data}
        pagination={false}
        columns={[
          { title: t("名称"), dataIndex: "name" },
          { title: t("前缀"), dataIndex: "prefix", render: (p: string) => <code>{p}</code> },
          { title: "scope", dataIndex: "scopes", render: (s: string[]) => s?.map((x) => <Tag key={x}>{x}</Tag>) },
          {
            title: t("状态"),
            render: (_, k) => (
              <Space size={4}>
                <Tag color={STATUS[k.status!]?.color}>{STATUS[k.status!]?.label ?? k.status}</Tag>
                {k.idle ? <Tag color="gold">{t("长期未使用")}</Tag> : null}
              </Space>
            ),
          },
          { title: t("最近使用"), dataIndex: "lastUsedAt", render: time },
          { title: t("过期时间"), dataIndex: "expiresAt", render: (v?: string) => (v ? time(v) : t("不过期")) },
          {
            title: t("操作"),
            render: (_, k) =>
              k.status === "ACTIVE" ? (
                <Space>
                  <Button
                    type="link"
                    size="small"
                    onClick={() =>
                      modal.confirm({
                        title: t("轮换 {{name}}？", { name: k.name }),
                        content: t("签发新 Key，旧 Key 在 24 小时后失效。"),
                        onOk: async () => {
                          try {
                            setIssued(await adminApi.rotateApiKey(k.keyId!, 24));
                            refresh();
                          } catch (e) {
                            fail(e);
                          }
                        },
                      })
                    }
                  >
                    {t("轮换")}</Button>
                  <Button
                    type="link"
                    size="small"
                    danger
                    onClick={() =>
                      modal.confirm({ title: t("吊销 {{name}}？", { name: k.name }), content: t("使用该 Key 的调用将立即被拒绝。"), onOk: () => revoke.mutateAsync(k.keyId!) })
                    }
                  >
                    {t("吊销")}</Button>
                </Space>
              ) : null,
          },
        ]}
      />

      <Modal title={t("签发 API Key")} open={creating} onCancel={() => setCreating(false)} footer={null} destroyOnHidden>
        <Form
          layout="vertical"
          initialValues={{ scopes: ["listing:read", "listing:write"] }}
          onFinish={async (v: { name: string; scopes: string[]; expiresAt?: { toISOString(): string } }) => {
            try {
              setIssued(await adminApi.createApiKey(v.name, v.scopes, v.expiresAt?.toISOString()));
              setCreating(false);
              refresh();
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item name="name" label={t("名称")} rules={[{ required: true, message: t("请填写调用方名称") }]}>
            <Input placeholder={t("如 Claude 发品 Agent")} />
          </Form.Item>
          <Form.Item name="scopes" label="scope" rules={[{ required: true, message: t("至少选择一个") }]}>
            <Checkbox.Group options={SCOPES} style={{ display: "grid" }} />
          </Form.Item>
          <Form.Item name="expiresAt" label={t("过期时间（可选）")}>
            <DatePicker showTime style={{ width: "100%" }} />
          </Form.Item>
          <Button type="primary" htmlType="submit">{t("签发")}</Button>
        </Form>
      </Modal>

      <Modal title={t("API Key 已签发")} open={!!issued} onCancel={() => setIssued(undefined)} onOk={() => setIssued(undefined)}>
        <Alert type="warning" showIcon message={t("明文只显示这一次，请立即复制并安全保存。")} style={{ marginBottom: 12 }} />
        <Typography.Paragraph copyable={{ text: issued?.plaintextKey }}>
          <code>{issued?.plaintextKey}</code>
        </Typography.Paragraph>
      </Modal>
    </Card>
  );
}
