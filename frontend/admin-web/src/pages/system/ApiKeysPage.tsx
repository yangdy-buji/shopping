import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Checkbox, DatePicker, Form, Input, Modal, Space, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { adminApi, type ApiKeyItem, type CreatedApiKey } from "../../api";

const SCOPES = [
  { value: "listing:read", label: "listing:read（读提交记录）" },
  { value: "listing:write", label: "listing:write（校验与提交）" },
  { value: "listing:publish", label: "listing:publish（审核通过后自动上架）" },
];

const STATUS: Record<string, { label: string; color: string }> = {
  ACTIVE: { label: "有效", color: "green" },
  REVOKED: { label: "已吊销", color: "default" },
  EXPIRED: { label: "已过期", color: "orange" },
};

const time = (v?: string) => (v ? new Date(v).toLocaleString("zh-CN") : "-");

/** 系统设置 / 发品协议 API Key：签发（明文只显示一次）、轮换（新旧并存 24 小时）与吊销。 */
export function ApiKeysPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [creating, setCreating] = useState(false);
  const [issued, setIssued] = useState<CreatedApiKey>();
  const keys = useQuery({ queryKey: ["open-api-keys"], queryFn: adminApi.apiKeys });
  const refresh = () => qc.invalidateQueries({ queryKey: ["open-api-keys"] });
  const fail = (e: unknown) => message.error(errorMessage(e, "操作失败"));
  const revoke = useMutation({ mutationFn: adminApi.revokeApiKey, onSuccess: refresh, onError: fail });

  return (
    <Card title="发品协议 API Key" extra={<Button type="primary" onClick={() => setCreating(true)}>签发 API Key</Button>}>
      <Typography.Paragraph type="secondary">
        外部 Agent 用 Authorization: Bearer &lt;key&gt; 调用 /open/listing/v1。listing:publish 默认不勾选；吊销立即生效。连续 90 天未使用的 Key 会提醒创建人，确认没人用请吊销。
      </Typography.Paragraph>
      <Table<ApiKeyItem>
        rowKey="keyId"
        loading={keys.isPending}
        dataSource={keys.data}
        pagination={false}
        columns={[
          { title: "名称", dataIndex: "name" },
          { title: "前缀", dataIndex: "prefix", render: (p: string) => <code>{p}</code> },
          { title: "scope", dataIndex: "scopes", render: (s: string[]) => s?.map((x) => <Tag key={x}>{x}</Tag>) },
          {
            title: "状态",
            render: (_, k) => (
              <Space size={4}>
                <Tag color={STATUS[k.status!]?.color}>{STATUS[k.status!]?.label ?? k.status}</Tag>
                {k.idle ? <Tag color="gold">长期未使用</Tag> : null}
              </Space>
            ),
          },
          { title: "最近使用", dataIndex: "lastUsedAt", render: time },
          { title: "过期时间", dataIndex: "expiresAt", render: (v?: string) => (v ? time(v) : "不过期") },
          {
            title: "操作",
            render: (_, k) =>
              k.status === "ACTIVE" ? (
                <Space>
                  <Button
                    size="small"
                    onClick={() =>
                      modal.confirm({
                        title: `轮换 ${k.name}？`,
                        content: "签发新 Key，旧 Key 在 24 小时后失效。",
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
                    轮换
                  </Button>
                  <Button
                    size="small"
                    danger
                    onClick={() =>
                      modal.confirm({ title: `吊销 ${k.name}？`, content: "使用该 Key 的调用将立即被拒绝。", onOk: () => revoke.mutateAsync(k.keyId!) })
                    }
                  >
                    吊销
                  </Button>
                </Space>
              ) : null,
          },
        ]}
      />

      <Modal title="签发 API Key" open={creating} onCancel={() => setCreating(false)} footer={null} destroyOnHidden>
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
          <Form.Item name="name" label="名称" rules={[{ required: true, message: "请填写调用方名称" }]}>
            <Input placeholder="如 Claude 发品 Agent" />
          </Form.Item>
          <Form.Item name="scopes" label="scope" rules={[{ required: true, message: "至少选择一个" }]}>
            <Checkbox.Group options={SCOPES} style={{ display: "grid" }} />
          </Form.Item>
          <Form.Item name="expiresAt" label="过期时间（可选）">
            <DatePicker showTime style={{ width: "100%" }} />
          </Form.Item>
          <Button type="primary" htmlType="submit">签发</Button>
        </Form>
      </Modal>

      <Modal title="API Key 已签发" open={!!issued} onCancel={() => setIssued(undefined)} onOk={() => setIssued(undefined)}>
        <Alert type="warning" showIcon message="明文只显示这一次，请立即复制并安全保存。" style={{ marginBottom: 12 }} />
        <Typography.Paragraph copyable={{ text: issued?.plaintextKey }}>
          <code>{issued?.plaintextKey}</code>
        </Typography.Paragraph>
      </Modal>
    </Card>
  );
}
