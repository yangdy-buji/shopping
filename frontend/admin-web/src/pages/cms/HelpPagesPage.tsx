import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Checkbox, DatePicker, Drawer, Form, Input, InputNumber, Modal, Space, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";

type S = AdminComponents["schemas"];
type CmsPageItem = S["CmsPageItem"];
type CmsPageDetail = S["CmsPageDetail"];
type CmsPageVersionItem = S["CmsPageVersionItem"];

const base = "/api/admin/v1/cms/pages";
const cmsApi = {
  list: () => request<CmsPageItem[]>(base),
  get: (id: string) => request<CmsPageDetail>(`${base}/${id}`),
  create: (body: { slug: string; title: string; category?: string; sortOrder?: number; body: string; changeSummary?: string }) =>
    request<CmsPageDetail>(base, { method: "POST", body }),
  saveDraft: (id: string, body: { title: string; body: string; changeSummary?: string; version: number }) =>
    request<CmsPageDetail>(`${base}/${id}/draft`, { method: "PUT", body }),
  meta: (id: string, body: { category?: string; sortOrder?: number; version: number }) =>
    request<CmsPageDetail>(`${base}/${id}/meta`, { method: "PUT", body }),
  publish: (id: string, effectiveAt: string | undefined, version: number, materialChange = false) =>
    request<CmsPageDetail>(`${base}/${id}/publish`, { method: "POST", body: { effectiveAt, version, ...(materialChange ? { materialChange } : {}) } }),
  archive: (id: string, archived: boolean, version: number) =>
    request<CmsPageDetail>(`${base}/${id}/archive`, { method: "POST", body: { archived, version } }),
};

const STATUS: Record<string, { label: string; color: string }> = {
  DRAFT: { label: "草稿", color: "default" },
  PUBLISHED: { label: "已发布", color: "green" },
  ARCHIVED: { label: "已下线", color: "red" },
};
const time = (v?: string | null) => (v ? new Date(v).toLocaleString("zh-CN") : "—");

function EditDrawer({ pageId, onClose }: { pageId: string; onClose: () => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["cms-page", pageId], queryFn: () => cmsApi.get(pageId) });
  const [form] = Form.useForm<{ title: string; body: string; changeSummary?: string }>();
  const [publishing, setPublishing] = useState(false);
  const page = q.data?.page;
  const versions = q.data?.versions ?? [];
  const draft = versions.find((v) => v.versionNo === page?.draftVersionNo);
  const start = draft ?? versions[0];

  const done = (text: string) => {
    message.success(text);
    qc.invalidateQueries({ queryKey: ["cms-page", pageId] });
    qc.invalidateQueries({ queryKey: ["cms-pages"] });
  };
  const fail = (e: unknown) => {
    message.error(errorMessage(e, "操作失败"));
    qc.invalidateQueries({ queryKey: ["cms-page", pageId] });
  };

  const save = async () => {
    const v = await form.validateFields();
    try {
      await cmsApi.saveDraft(pageId, { ...v, version: page!.version! });
      done("草稿已保存；发布前买家看不到");
    } catch (e) {
      fail(e);
    }
  };
  const policy = page?.type === "POLICY";
  const publish = async (v: { effectiveAt?: { toISOString(): string }; materialChange?: boolean }) => {
    try {
      await cmsApi.publish(pageId, v.effectiveAt?.toISOString(), page!.version!, policy && !!v.materialChange);
      setPublishing(false);
      done(v.materialChange ? "已发布；买家站立即更新，重大变更邮件按每分钟额度分批发出" : "已发布；买家站立即更新（失效失败时最迟 60 秒）");
    } catch (e) {
      fail(e);
    }
  };
  const restoreInto = (v: CmsPageVersionItem) => form.setFieldsValue({ title: v.title, body: v.body, changeSummary: `恢复自版本 ${v.versionNo}` });
  const toggleArchive = async () => {
    try {
      await cmsApi.archive(pageId, page!.status !== "ARCHIVED", page!.version!);
      done(page!.status === "ARCHIVED" ? "已恢复" : "已下线");
    } catch (e) {
      fail(e);
    }
  };

  return (
    <Drawer open width={760} onClose={onClose} title={page ? `${policy ? "/policies" : "/help"}/${page.slug}` : ""} destroyOnHidden>
      {page && (
        <Space direction="vertical" size="middle" style={{ width: "100%" }}>
          <Typography.Text>
            买家当前版本：{page.liveVersionNo ?? "无"}
            {page.scheduledAt && `；定时生效：${time(page.scheduledAt)}`}
            {page.draftVersionNo && `；草稿：版本 ${page.draftVersionNo}`}
          </Typography.Text>
          <Form
            form={form}
            layout="vertical"
            key={start?.versionNo}
            initialValues={{ title: start?.title, body: start?.body, changeSummary: draft?.changeSummary }}
          >
            <Form.Item label="标题（英文，买家可见）" name="title" rules={[{ required: true, max: 255 }]}>
              <Input />
            </Form.Item>
            <Form.Item
              label="正文"
              name="body"
              rules={[{ required: true }]}
              extra={
                policy
                  ? "受限 HTML：只允许 p、h2、h3、ul、ol、li、strong、a、section、div、table 等标签与 class、id、href 等属性；占位符 {{F.returnWindowDays}}（政策事实）、{{legal.entityName}} / {{legal.contactEmail}} / {{legal.address}}（站点配置）；<contact-email subject=\"…\"></contact-email>、<mailing-address subject=\"…\"></mailing-address>。不合法的内容保存时被拒绝。"
                  : "支持 ## 标题、- 列表、1. 列表、**粗体**、[文字](/orders) 链接；链接只允许站内路径或 https；不支持 HTML。"
              }
            >
              <Input.TextArea rows={policy ? 20 : 14} style={policy ? { fontFamily: "monospace", fontSize: 12 } : undefined} />
            </Form.Item>
            <Form.Item label="变更说明" name="changeSummary" rules={[{ max: 512 }]}>
              <Input />
            </Form.Item>
          </Form>
          <Space>
            <Button onClick={save}>保存草稿</Button>
            <Button type="primary" disabled={!draft} onClick={() => setPublishing(true)}>
              发布草稿
            </Button>
            {!policy && (
              <Button danger={page.status !== "ARCHIVED"} onClick={toggleArchive}>
                {page.status === "ARCHIVED" ? "恢复" : "下线"}
              </Button>
            )}
          </Space>
          <Table<CmsPageVersionItem>
            rowKey="versionNo"
            size="small"
            pagination={false}
            dataSource={versions}
            columns={[
              { title: "版本", dataIndex: "versionNo" },
              { title: "状态", dataIndex: "status", render: (s: string) => (s === "PUBLISHED" ? "已发布" : "草稿") },
              { title: "生效时间", dataIndex: "effectiveAt", render: time },
              { title: "重大变更", dataIndex: "materialChange", render: (m?: boolean) => (m ? <Tag color="orange">已告知买家</Tag> : "—") },
              { title: "发布人", dataIndex: "publishedBy" },
              { title: "说明", dataIndex: "changeSummary" },
              {
                title: "操作",
                render: (_, v) => (
                  <Button size="small" type="link" onClick={() => restoreInto(v)}>
                    载入编辑器
                  </Button>
                ),
              },
            ]}
          />
        </Space>
      )}
      <Modal title="发布草稿" open={publishing} onCancel={() => setPublishing(false)} footer={null} destroyOnHidden>
        <Form layout="vertical" onFinish={publish}>
          <Form.Item label="生效时间（留空立即生效）" name="effectiveAt">
            <DatePicker showTime style={{ width: "100%" }} />
          </Form.Item>
          {policy && (
            <>
              <Alert
                type="warning"
                showIcon
                style={{ marginBottom: 12 }}
                message="政策正文须经律师审阅（docs/legal/review-checklist.md）。Last updated 显示生效日；Terms 生效时自动更新条款版本。"
              />
              <Form.Item name="materialChange" valuePropName="checked" extra="勾选后发布时给所有有账号的买家分批发邮件（写明生效日）。主流做法：重大变更提前 30 天告知。">
                <Checkbox>重大变更（邮件告知买家）</Checkbox>
              </Form.Item>
            </>
          )}
          <Button type="primary" htmlType="submit">
            确认发布
          </Button>
        </Form>
      </Modal>
    </Drawer>
  );
}

/** 内容与通知 / 帮助中心与政策页（管理后台 #15，变更 iteration-5 #243–#245、#520–#523）：版本化发布，已发布版本不可改；政策页不能下线、可标重大变更。 */
export function HelpPagesPage() {
  const [tab, setTab] = useState("HELP");
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [creating, setCreating] = useState(false);
  const [editing, setEditing] = useState<string>();
  const list = useQuery({ queryKey: ["cms-pages"], queryFn: cmsApi.list });

  const create = async (v: { slug: string; title: string; category?: string; sortOrder?: number; body: string }) => {
    try {
      const r = await cmsApi.create(v);
      setCreating(false);
      setEditing(r.page?.id);
      qc.invalidateQueries({ queryKey: ["cms-pages"] });
    } catch (e) {
      message.error(errorMessage(e, "创建失败"));
    }
  };

  return (
    <Card
      title="帮助中心与政策页"
      extra={
        tab === "HELP" && (
          <Button type="primary" onClick={() => setCreating(true)}>
            新建文章
          </Button>
        )
      }
    >
      <Tabs
        activeKey={tab}
        onChange={setTab}
        items={[
          { key: "HELP", label: "帮助文章" },
          { key: "POLICY", label: "政策页" },
        ]}
      />
      <Table<CmsPageItem>
        rowKey="id"
        size="small"
        loading={list.isPending}
        dataSource={list.data?.filter((p) => (p.type ?? "HELP") === tab)}
        pagination={false}
        columns={[
          { title: "分组", dataIndex: "category" },
          { title: "标题", dataIndex: "title" },
          { title: "地址", dataIndex: "slug", render: (s: string, r) => <code>{r.type === "POLICY" ? "/policies" : "/help"}/{s}</code> },
          { title: "状态", dataIndex: "status", render: (s: string) => <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag> },
          { title: "当前版本", dataIndex: "liveVersionNo" },
          { title: "草稿", dataIndex: "draftVersionNo", render: (v?: number) => (v ? <Tag color="blue">版本 {v}</Tag> : "—") },
          { title: "定时", dataIndex: "scheduledAt", render: time },
          { title: "更新时间", dataIndex: "updatedAt", render: time },
          {
            title: "操作",
            render: (_, r) => (
              <Button size="small" onClick={() => setEditing(r.id)} aria-label={`编辑 ${r.slug}`}>
                编辑
              </Button>
            ),
          },
        ]}
      />
      {editing && <EditDrawer pageId={editing} onClose={() => setEditing(undefined)} />}
      <Modal title="新建帮助文章" open={creating} onCancel={() => setCreating(false)} footer={null} destroyOnHidden width={640}>
        <Form layout="vertical" onFinish={create}>
          <Form.Item label="地址（/help/ 之后的部分）" name="slug" rules={[{ required: true, pattern: /^[a-z0-9]+(-[a-z0-9]+)*$/, message: "小写字母、数字与单个连字符" }]}>
            <Input placeholder="track-your-order" />
          </Form.Item>
          <Form.Item label="标题（英文）" name="title" rules={[{ required: true, max: 255 }]}>
            <Input />
          </Form.Item>
          <Form.Item label="分组（英文）" name="category" rules={[{ max: 64 }]}>
            <Input placeholder="Orders" />
          </Form.Item>
          <Form.Item label="排序" name="sortOrder">
            <InputNumber min={0} />
          </Form.Item>
          <Form.Item label="正文" name="body" rules={[{ required: true }]}>
            <Input.TextArea rows={8} />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            保存为草稿
          </Button>
        </Form>
      </Modal>
    </Card>
  );
}
