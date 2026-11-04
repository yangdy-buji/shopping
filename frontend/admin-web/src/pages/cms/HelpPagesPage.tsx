import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { App, Button, Card, DatePicker, Drawer, Form, Input, InputNumber, Modal, Space, Table, Tag, Typography } from "antd";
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
  publish: (id: string, effectiveAt: string | undefined, version: number) =>
    request<CmsPageDetail>(`${base}/${id}/publish`, { method: "POST", body: { effectiveAt, version } }),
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
  const publish = async (v: { effectiveAt?: { toISOString(): string } }) => {
    try {
      await cmsApi.publish(pageId, v.effectiveAt?.toISOString(), page!.version!);
      setPublishing(false);
      done("已发布；买家最迟 60 秒后看到");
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
    <Drawer open width={760} onClose={onClose} title={page ? `/help/${page.slug}` : ""} destroyOnHidden>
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
              extra="支持 ## 标题、- 列表、1. 列表、**粗体**、[文字](/orders) 链接；链接只允许站内路径或 https；不支持 HTML。"
            >
              <Input.TextArea rows={14} />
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
            <Button danger={page.status !== "ARCHIVED"} onClick={toggleArchive}>
              {page.status === "ARCHIVED" ? "恢复" : "下线"}
            </Button>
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
          <Button type="primary" htmlType="submit">
            确认发布
          </Button>
        </Form>
      </Modal>
    </Drawer>
  );
}

/** 内容与通知 / 帮助中心（管理后台 #15，变更 iteration-5 #243–#245）：版本化发布，已发布版本不可改。政策页仍在代码中（见变更 #244）。 */
export function HelpPagesPage() {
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
      title="帮助中心"
      extra={
        <Button type="primary" onClick={() => setCreating(true)}>
          新建文章
        </Button>
      }
    >
      <Table<CmsPageItem>
        rowKey="id"
        size="small"
        loading={list.isPending}
        dataSource={list.data}
        pagination={false}
        columns={[
          { title: "分组", dataIndex: "category" },
          { title: "标题", dataIndex: "title" },
          { title: "地址", dataIndex: "slug", render: (s: string) => <code>/help/{s}</code> },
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
