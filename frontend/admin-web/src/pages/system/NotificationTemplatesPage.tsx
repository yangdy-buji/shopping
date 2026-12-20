import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Checkbox, Drawer, Form, Input, Modal, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { notifyApi, type NotifyMappingItem, type NotifyPreview, type NotifyTemplateItem } from "./opsApi";
import { t as tr } from "../../i18n";
import { useCloseGuard } from "../../ui/useCloseGuard";
import { formatSiteTime } from "../../siteTime";

const CATEGORY: Record<string, string> = { TRANSACTIONAL: tr("交易"), MARKETING: tr("营销"), OPS: tr("运营") };
const VERSION_STATUS: Record<string, { label: string; color: string }> = {
  ACTIVE: { label: tr("生效中"), color: "green" },
  DRAFT: { label: tr("草稿"), color: "blue" },
  RETIRED: { label: tr("已停用"), color: "default" },
};
const CHANNELS = ["EMAIL", "INBOX", "SMS"];
/** 消息渠道（后端 MessageChannel）。 */
export const CHANNEL_LABEL: Record<string, string> = { EMAIL: tr("邮件"), INBOX: tr("站内信"), SMS: tr("短信") };
const time = (v?: string | null) => (v ? formatSiteTime(v) : "—");

function TemplateDrawer({ item, onClose }: { item: NotifyTemplateItem; onClose: () => void }) {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const code = item.templateCode!;
  const channel = item.channel!;
  const locale = item.locale ?? "en-US";
  const [form] = Form.useForm<{ subject?: string; body: string }>();
  const [preview, setPreview] = useState<NotifyPreview>();
  // 主题 / 正文改过没存草稿就关抽屉先确认（外部 review 2026-12-19）
  const [dirty, setDirty] = useState(false);
  const close = useCloseGuard(dirty, onClose);
  const detail = useQuery({ queryKey: ["notify-template", code, channel, locale], queryFn: () => notifyApi.template(code, channel, locale) });
  const versions = detail.data?.versions ?? [];
  const draft = versions.find((v) => v.status === "DRAFT");
  const active = versions.find((v) => v.status === "ACTIVE");
  const base = draft ?? active;

  const refresh = () => {
    qc.invalidateQueries({ queryKey: ["notify-template", code, channel, locale] });
    qc.invalidateQueries({ queryKey: ["notify-templates"] });
  };
  const fail = (e: unknown) => void message.error(errorMessage(e, tr("操作失败")));

  const save = async () => {
    const v = await form.validateFields();
    try {
      await notifyApi.saveDraft(code, channel, { subject: v.subject, body: v.body, expectedDraftUpdatedAt: draft?.updatedAt }, locale);
      message.success(tr("草稿已保存，发布后才会生效"));
      setDirty(false);
      refresh();
    } catch (e) {
      fail(e);
    }
  };
  const showPreview = async () => {
    const v = await form.validateFields();
    try {
      setPreview(await notifyApi.preview(code, channel, v.subject, v.body, locale));
    } catch (e) {
      fail(e);
    }
  };
  const publish = () =>
    modal.confirm({
      title: tr("发布 {{code}} 版本 {{version}}？", { code, version: draft!.version }),
      content: tr("发布后新发出的消息立即使用此版本；发送中重投的消息仍用原版本。操作记审计。"),
      onOk: async () => {
        try {
          await notifyApi.publish(code, channel, draft!.version!, draft!.updatedAt, locale);
          message.success(tr("已发布"));
          refresh();
        } catch (e) {
          fail(e);
        }
      },
    });

  return (
    <Drawer open width={720} onClose={close} title={`${code} · ${CHANNEL_LABEL[channel] ?? channel} · ${locale}`} destroyOnHidden>
      {detail.data && base && (
        <Space direction="vertical" size="middle" style={{ width: "100%" }}>
          <Typography.Text>
            {tr("分类")}{" "}{CATEGORY[detail.data.category ?? ""] ?? detail.data.category}{tr("（不可修改）。可用变量：")}{(detail.data.variables ?? []).map((v) => (
              <Tag key={v}>{`{{${v}}}`}</Tag>
            ))}
          </Typography.Text>
          {(detail.data.requiredVariables ?? []).length > 0 && (
            <Alert type="warning" showIcon message={tr("法定要素，必须保留：{{value}}", { value: detail.data.requiredVariables!.join("、") })} />
          )}
          <Form form={form} layout="vertical" key={`${base.version}`} initialValues={{ subject: base.subject, body: base.body?.replaceAll("\\n", "\n") }} onValuesChange={() => setDirty(true)}>
            {channel !== "INBOX" && base.subject != null && (
              <Form.Item label={tr("主题")} name="subject" rules={[{ required: true, max: 255 }]}>
                <Input />
              </Form.Item>
            )}
            {channel === "INBOX" && (
              <Form.Item label={tr("标题")} name="subject" rules={[{ required: true, max: 255 }]}>
                <Input />
              </Form.Item>
            )}
            <Form.Item label={tr("正文")} name="body" rules={[{ required: true }]}>
              <Input.TextArea rows={10} />
            </Form.Item>
          </Form>
          <Space>
            <Button onClick={save}>{tr("保存草稿")}</Button>
            <Button onClick={showPreview}>{tr("预览")}</Button>
            <Button type="primary" disabled={!draft} onClick={publish}>
              {tr("发布草稿")}</Button>
          </Space>
          <Table
            rowKey="version"
            size="small"
            pagination={false}
            dataSource={versions}
            columns={[
              { title: tr("版本"), dataIndex: "version" },
              {
                title: tr("状态"),
                dataIndex: "status",
                render: (s: string) => <Tag color={VERSION_STATUS[s]?.color}>{VERSION_STATUS[s]?.label ?? s}</Tag>,
              },
              { title: tr("主题"), dataIndex: "subject" },
              { title: tr("更新人"), dataIndex: "updatedBy" },
              { title: tr("更新时间"), dataIndex: "updatedAt", render: time },
            ]}
          />
        </Space>
      )}
      <Modal title={tr("预览（未给值的变量显示为 [name]）")} open={!!preview} onCancel={() => setPreview(undefined)} footer={null}>
        <Typography.Title level={5}>{preview?.subject}</Typography.Title>
        <pre style={{ whiteSpace: "pre-wrap" }}>{preview?.body}</pre>
      </Modal>
    </Drawer>
  );
}

/** 新建语言版本（变更 iteration-5 #529）：复制英文生效版本为草稿；账号有语言偏好后按收件人语言选模板，没有该语言回退 en-US。 */
function LocaleModal({ item, onClose, onCreated }: { item: NotifyTemplateItem; onClose: () => void; onCreated: (t: NotifyTemplateItem) => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const create = async (v: { locale: string }) => {
    try {
      const d = await notifyApi.createLocale(item.templateCode!, item.channel!, v.locale.trim(), item.locale ?? "en-US");
      message.success(tr("已复制为草稿，翻译后发布"));
      qc.invalidateQueries({ queryKey: ["notify-templates"] });
      onCreated({ ...item, locale: d.locale, activeVersion: undefined, draftVersion: 1 });
    } catch (e) {
      message.error(errorMessage(e, tr("新建失败")));
    }
  };
  return (
    <Modal title={tr("新建语言版本：{{templateCode}} · {{channel}}", { templateCode: item.templateCode, channel: CHANNEL_LABEL[item.channel ?? ""] ?? item.channel })} open onCancel={onClose} footer={null} destroyOnHidden>
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 12 }}
        message={tr("一期账号语言固定 en-US，新语言发布后要等账号支持语言偏好才会被选中。")}
      />
      <Form layout="vertical" onFinish={create}>
        <Form.Item label={tr("语言（如 es-US）")} name="locale" rules={[{ required: true, pattern: /^[a-z]{2}-[A-Z]{2}$/, message: tr("格式如 es-US") }]}>
          <Input />
        </Form.Item>
        <Button type="primary" htmlType="submit">
          {tr("复制为草稿")}</Button>
      </Form>
    </Modal>
  );
}

function TemplatesTab() {
  const [keyword, setKeyword] = useState("");
  const [open, setOpen] = useState<NotifyTemplateItem>();
  const [localeOf, setLocaleOf] = useState<NotifyTemplateItem>();
  const list = useQuery({ queryKey: ["notify-templates"], queryFn: notifyApi.templates });
  const rows = (list.data ?? []).filter((t) => !keyword || t.templateCode?.toLowerCase().includes(keyword.toLowerCase()));
  return (
    <>
      <Input.Search placeholder={tr("按模板编码搜索")} allowClear aria-label={tr("按模板编码搜索")} style={{ width: 320, marginBottom: 12 }} onSearch={setKeyword} />
      <Table<NotifyTemplateItem>
        rowKey={(t) => `${t.templateCode}:${t.channel}:${t.locale}`}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 384px)" }}
        loading={list.isPending}
        dataSource={rows}
        columns={[
          { title: tr("模板编码"), dataIndex: "templateCode", render: (c: string) => <code>{c}</code> },
          { title: tr("渠道"), dataIndex: "channel", render: (c: string) => CHANNEL_LABEL[c] ?? c },
          { title: tr("语言"), dataIndex: "locale" },
          { title: tr("分类"), dataIndex: "category", render: (c: string) => CATEGORY[c] ?? c },
          { title: tr("主题"), dataIndex: "subject" },
          { title: tr("生效版本"), dataIndex: "activeVersion" },
          { title: tr("草稿"), dataIndex: "draftVersion", render: (v?: number) => (v ? <Tag color="blue">{tr("版本")}{" "}{v}</Tag> : "—") },
          {
            title: tr("操作"),
            render: (_, r) => (
              <Space size={0}>
                <Button size="small" type="link" onClick={() => setOpen(r)} aria-label={tr("编辑 {{templateCode}} {{channel}}{{value}}", { templateCode: r.templateCode, channel: r.channel, value: r.locale && r.locale !== "en-US" ? ` ${r.locale}` : "" })}>
                  {tr("编辑")}</Button>
                {r.locale === "en-US" && (
                  <Button size="small" type="link" onClick={() => setLocaleOf(r)} aria-label={tr("新建语言 {{templateCode}} {{channel}}", { templateCode: r.templateCode, channel: r.channel })}>
                    {tr("新建语言")}</Button>
                )}
              </Space>
            ),
          },
        ]}
      />
      {open && <TemplateDrawer key={`${open.templateCode}:${open.channel}:${open.locale}`} item={open} onClose={() => setOpen(undefined)} />}
      {localeOf && (
        <LocaleModal
          item={localeOf}
          onClose={() => setLocaleOf(undefined)}
          onCreated={(t) => {
            setLocaleOf(undefined);
            setOpen(t);
          }}
        />
      )}
    </>
  );
}

function MappingsTab() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const list = useQuery({ queryKey: ["notify-mappings"], queryFn: notifyApi.mappings });
  const [editing, setEditing] = useState<NotifyMappingItem>();
  const update = async (m: NotifyMappingItem, enabled: boolean, channels: string[], filterExpr?: string) => {
    try {
      await notifyApi.updateMapping(m.id!, enabled, channels, m.version!, filterExpr);
      setEditing(undefined);
      message.success(tr("已修改，立即生效"));
    } catch (e) {
      message.error(errorMessage(e, tr("修改失败")));
    }
    qc.invalidateQueries({ queryKey: ["notify-mappings"] });
  };
  const toggle = (m: NotifyMappingItem, enabled: boolean) =>
    modal.confirm({
      title: `${enabled ? tr("启用") : tr("停用")} ${m.eventType} → ${m.templateCode}？`,
      content: enabled ? undefined : tr("停用后这个事件不再发这条通知。立即生效，操作记审计。"),
      onOk: () => update(m, enabled, m.channels ?? []),
    });
  return (
    <>
      <Typography.Paragraph type="secondary">
        {tr("事件由代码监听，这里只能启停、调整渠道与加发送前过滤；渠道须有该模板的生效版本。“代码判定”是监听器里已实现的条件（只读说明）。")}</Typography.Paragraph>
      <Table<NotifyMappingItem>
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 384px)" }}
        loading={list.isPending}
        dataSource={list.data}
        pagination={{ pageSize: 50 }}
        columns={[
          { title: tr("事件"), dataIndex: "eventType", render: (e: string) => <code>{e}</code> },
          { title: tr("接收方"), dataIndex: "recipientRole" },
          { title: tr("模板"), dataIndex: "templateCode", render: (e: string) => <code>{e}</code> },
          {
            title: tr("渠道"),
            dataIndex: "channels",
            render: (c: string[] = [], m) => (
              <Checkbox.Group
                options={CHANNELS.map((x) => ({ label: CHANNEL_LABEL[x], value: x, disabled: m.required && c.includes(x) }))}
                value={c}
                aria-label={tr("渠道 {{templateCode}}", { templateCode: m.templateCode })}
                onChange={(next) => update(m, m.enabled!, next as string[])}
              />
            ),
          },
          {
            title: tr("代码判定"),
            dataIndex: "conditionExpr",
            render: (c?: string) => (c ? <Typography.Text type="secondary" code>{c}</Typography.Text> : "—"),
          },
          {
            title: tr("过滤条件"),
            dataIndex: "filterExpr",
            render: (f: string | undefined, m) => (
              <Space>
                {f ? <code>{f}</code> : <Typography.Text type="secondary">{tr("不过滤")}</Typography.Text>}
                {!m.required && (
                  <Button size="small" type="link" onClick={() => setEditing(m)} aria-label={tr("过滤条件 {{templateCode}}", { templateCode: m.templateCode })}>
                    {tr("编辑")}</Button>
                )}
              </Space>
            ),
          },
          {
            title: tr("启用"),
            dataIndex: "enabled",
            render: (v: boolean, m) => (
              <Space>
                <Switch checked={v} disabled={m.required} aria-label={tr("启用 {{eventType}} {{templateCode}}", { eventType: m.eventType, templateCode: m.templateCode })} onChange={(next) => toggle(m, next)} />
                {m.required && <Tag color="red">{tr("合规必发")}</Tag>}
              </Space>
            ),
          },
        ]}
      />
      <Modal title={tr("过滤条件：{{eventType}} → {{templateCode}}", { eventType: editing?.eventType, templateCode: editing?.templateCode })} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
        <Form layout="vertical" initialValues={{ filterExpr: editing?.filterExpr ?? "" }} onFinish={(v: { filterExpr: string }) => update(editing!, editing!.enabled!, editing!.channels ?? [], v.filterExpr ?? "")}>
          <Form.Item
            label={tr("条件（留空 = 不过滤）")}
            name="filterExpr"
            rules={[{ max: 255 }]}
            extra={tr("只能引用该模板的变量或 tag:，例：failReason == AUTH_REQUIRED、tag:plat.oversize、level in (2, 3) && queue != VIP。不满足的发送记“已拦截 / NOTIFY_CONDITION_NOT_MET”，发送日志可查。")}
          >
            <Input />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {tr("保存")}</Button>
        </Form>
      </Modal>
    </>
  );
}

/** 内容与通知 / 通知模板（管理后台 #15，变更 iteration-5 #246–#248）。 */
export function NotificationTemplatesPage() {
  return (
    <Card title={tr("通知模板与映射")}>
      <Tabs
        items={[
          { key: "templates", label: tr("模板"), children: <TemplatesTab /> },
          { key: "mappings", label: tr("事件映射"), children: <MappingsTab /> },
        ]}
      />
    </Card>
  );
}
