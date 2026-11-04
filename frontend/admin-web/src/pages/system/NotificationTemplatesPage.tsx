import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Checkbox, Drawer, Form, Input, Modal, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { notifyApi, type NotifyMappingItem, type NotifyPreview, type NotifyTemplateItem } from "./opsApi";

const CATEGORY: Record<string, string> = { TRANSACTIONAL: "交易", MARKETING: "营销", OPS: "运营" };
const VERSION_STATUS: Record<string, { label: string; color: string }> = {
  ACTIVE: { label: "生效中", color: "green" },
  DRAFT: { label: "草稿", color: "blue" },
  RETIRED: { label: "已停用", color: "default" },
};
const CHANNELS = ["EMAIL", "INBOX", "SMS"];
const time = (v?: string | null) => (v ? new Date(v).toLocaleString("zh-CN") : "—");

function TemplateDrawer({ item, onClose }: { item: NotifyTemplateItem; onClose: () => void }) {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const code = item.templateCode!;
  const channel = item.channel!;
  const [form] = Form.useForm<{ subject?: string; body: string }>();
  const [preview, setPreview] = useState<NotifyPreview>();
  const detail = useQuery({ queryKey: ["notify-template", code, channel], queryFn: () => notifyApi.template(code, channel) });
  const versions = detail.data?.versions ?? [];
  const draft = versions.find((v) => v.status === "DRAFT");
  const active = versions.find((v) => v.status === "ACTIVE");
  const base = draft ?? active;

  const refresh = () => {
    qc.invalidateQueries({ queryKey: ["notify-template", code, channel] });
    qc.invalidateQueries({ queryKey: ["notify-templates"] });
  };
  const fail = (e: unknown) => message.error(errorMessage(e, "操作失败"));

  const save = async () => {
    const v = await form.validateFields();
    try {
      await notifyApi.saveDraft(code, channel, { subject: v.subject, body: v.body, expectedDraftUpdatedAt: draft?.updatedAt });
      message.success("草稿已保存，发布后才会生效");
      refresh();
    } catch (e) {
      fail(e);
    }
  };
  const showPreview = async () => {
    const v = await form.validateFields();
    try {
      setPreview(await notifyApi.preview(code, channel, v.subject, v.body));
    } catch (e) {
      fail(e);
    }
  };
  const publish = () =>
    modal.confirm({
      title: `发布 ${code} 版本 ${draft!.version}？`,
      content: "发布后新发出的消息立即使用此版本；发送中重投的消息仍用原版本。操作记审计。",
      onOk: async () => {
        try {
          await notifyApi.publish(code, channel, draft!.version!, draft!.updatedAt);
          message.success("已发布");
          refresh();
        } catch (e) {
          fail(e);
        }
      },
    });

  return (
    <Drawer open width={720} onClose={onClose} title={`${code} · ${channel}`} destroyOnHidden>
      {detail.data && base && (
        <Space direction="vertical" size="middle" style={{ width: "100%" }}>
          <Typography.Text>
            分类 {CATEGORY[detail.data.category ?? ""] ?? detail.data.category}（不可修改）。可用变量：
            {(detail.data.variables ?? []).map((v) => (
              <Tag key={v}>{`{{${v}}}`}</Tag>
            ))}
          </Typography.Text>
          {(detail.data.requiredVariables ?? []).length > 0 && (
            <Alert type="warning" showIcon message={`法定要素，必须保留：${detail.data.requiredVariables!.join("、")}`} />
          )}
          <Form form={form} layout="vertical" key={`${base.version}`} initialValues={{ subject: base.subject, body: base.body?.replaceAll("\\n", "\n") }}>
            {channel !== "INBOX" && base.subject != null && (
              <Form.Item label="主题" name="subject" rules={[{ required: true, max: 255 }]}>
                <Input />
              </Form.Item>
            )}
            {channel === "INBOX" && (
              <Form.Item label="标题" name="subject" rules={[{ required: true, max: 255 }]}>
                <Input />
              </Form.Item>
            )}
            <Form.Item label="正文" name="body" rules={[{ required: true }]}>
              <Input.TextArea rows={10} />
            </Form.Item>
          </Form>
          <Space>
            <Button onClick={save}>保存草稿</Button>
            <Button onClick={showPreview}>预览</Button>
            <Button type="primary" disabled={!draft} onClick={publish}>
              发布草稿
            </Button>
          </Space>
          <Table
            rowKey="version"
            size="small"
            pagination={false}
            dataSource={versions}
            columns={[
              { title: "版本", dataIndex: "version" },
              {
                title: "状态",
                dataIndex: "status",
                render: (s: string) => <Tag color={VERSION_STATUS[s]?.color}>{VERSION_STATUS[s]?.label ?? s}</Tag>,
              },
              { title: "主题", dataIndex: "subject" },
              { title: "更新人", dataIndex: "updatedBy" },
              { title: "更新时间", dataIndex: "updatedAt", render: time },
            ]}
          />
        </Space>
      )}
      <Modal title="预览（未给值的变量显示为 [name]）" open={!!preview} onCancel={() => setPreview(undefined)} footer={null}>
        <Typography.Title level={5}>{preview?.subject}</Typography.Title>
        <pre style={{ whiteSpace: "pre-wrap" }}>{preview?.body}</pre>
      </Modal>
    </Drawer>
  );
}

function TemplatesTab() {
  const [keyword, setKeyword] = useState("");
  const [open, setOpen] = useState<NotifyTemplateItem>();
  const list = useQuery({ queryKey: ["notify-templates"], queryFn: notifyApi.templates });
  const rows = (list.data ?? []).filter((t) => !keyword || t.templateCode?.toLowerCase().includes(keyword.toLowerCase()));
  return (
    <>
      <Input.Search placeholder="按模板编码搜索" allowClear aria-label="按模板编码搜索" style={{ width: 320, marginBottom: 12 }} onSearch={setKeyword} />
      <Table<NotifyTemplateItem>
        rowKey={(t) => `${t.templateCode}:${t.channel}:${t.locale}`}
        size="small"
        loading={list.isPending}
        dataSource={rows}
        columns={[
          { title: "模板编码", dataIndex: "templateCode", render: (c: string) => <code>{c}</code> },
          { title: "渠道", dataIndex: "channel" },
          { title: "语言", dataIndex: "locale" },
          { title: "分类", dataIndex: "category", render: (c: string) => CATEGORY[c] ?? c },
          { title: "主题", dataIndex: "subject" },
          { title: "生效版本", dataIndex: "activeVersion" },
          { title: "草稿", dataIndex: "draftVersion", render: (v?: number) => (v ? <Tag color="blue">版本 {v}</Tag> : "—") },
          {
            title: "操作",
            render: (_, r) => (
              <Button size="small" onClick={() => setOpen(r)} aria-label={`编辑 ${r.templateCode} ${r.channel}`}>
                编辑
              </Button>
            ),
          },
        ]}
      />
      {open && <TemplateDrawer item={open} onClose={() => setOpen(undefined)} />}
    </>
  );
}

function MappingsTab() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const list = useQuery({ queryKey: ["notify-mappings"], queryFn: notifyApi.mappings });
  const update = async (m: NotifyMappingItem, enabled: boolean, channels: string[]) => {
    try {
      await notifyApi.updateMapping(m.id!, enabled, channels, m.version!);
      message.success("已修改，立即生效");
    } catch (e) {
      message.error(errorMessage(e, "修改失败"));
    }
    qc.invalidateQueries({ queryKey: ["notify-mappings"] });
  };
  const toggle = (m: NotifyMappingItem, enabled: boolean) =>
    modal.confirm({
      title: `${enabled ? "启用" : "停用"} ${m.eventType} → ${m.templateCode}？`,
      content: enabled ? undefined : "停用后这个事件不再发这条通知。立即生效，操作记审计。",
      onOk: () => update(m, enabled, m.channels ?? []),
    });
  return (
    <>
      <Typography.Paragraph type="secondary">事件由代码监听，这里只能启停与调整渠道；渠道须有该模板的生效版本。</Typography.Paragraph>
      <Table<NotifyMappingItem>
        rowKey="id"
        size="small"
        loading={list.isPending}
        dataSource={list.data}
        pagination={{ pageSize: 50 }}
        columns={[
          { title: "事件", dataIndex: "eventType", render: (e: string) => <code>{e}</code> },
          { title: "接收方", dataIndex: "recipientRole" },
          { title: "模板", dataIndex: "templateCode", render: (e: string) => <code>{e}</code> },
          {
            title: "渠道",
            dataIndex: "channels",
            render: (c: string[] = [], m) => (
              <Checkbox.Group
                options={CHANNELS.map((x) => ({ label: x, value: x, disabled: m.required && c.includes(x) }))}
                value={c}
                aria-label={`渠道 ${m.templateCode}`}
                onChange={(next) => update(m, m.enabled!, next as string[])}
              />
            ),
          },
          {
            title: "启用",
            dataIndex: "enabled",
            render: (v: boolean, m) => (
              <Space>
                <Switch checked={v} disabled={m.required} aria-label={`启用 ${m.eventType} ${m.templateCode}`} onChange={(next) => toggle(m, next)} />
                {m.required && <Tag color="red">合规必发</Tag>}
              </Space>
            ),
          },
        ]}
      />
    </>
  );
}

/** 内容与通知 / 通知模板（管理后台 #15，变更 iteration-5 #246–#248）。 */
export function NotificationTemplatesPage() {
  return (
    <Card title="通知模板与映射">
      <Tabs
        items={[
          { key: "templates", label: "模板", children: <TemplatesTab /> },
          { key: "mappings", label: "事件映射", children: <MappingsTab /> },
        ]}
      />
    </Card>
  );
}
