import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { Alert, App, Card, Checkbox, DatePicker, Drawer, Form, Input, InputNumber, Modal, Space, Table, Tabs, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { t } from "../../i18n";
import { useCloseGuard } from "../../ui/useCloseGuard";
import { formatSiteTime } from "../../siteTime";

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
  DRAFT: { label: t("草稿"), color: "default" },
  PUBLISHED: { label: t("已发布"), color: "green" },
  ARCHIVED: { label: t("已下线"), color: "red" },
};
const time = (v?: string | null) => (v ? formatSiteTime(v) : "—");

function EditDrawer({ pageId, onClose }: { pageId: string; onClose: () => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["cms-page", pageId], queryFn: () => cmsApi.get(pageId) });
  const [form] = Form.useForm<{ title: string; body: string; changeSummary?: string }>();
  const [publishing, setPublishing] = useState(false);
  // 标题 / 正文改过没存草稿就关抽屉先确认（外部 review 2026-12-19）
  const [dirty, setDirty] = useState(false);
  const close = useCloseGuard(dirty, onClose);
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
    message.error(errorMessage(e, t("操作失败")));
    qc.invalidateQueries({ queryKey: ["cms-page", pageId] });
  };

  const save = async () => {
    const v = await form.validateFields();
    try {
      await cmsApi.saveDraft(pageId, { ...v, version: page!.version! });
      setDirty(false);
      done(t("草稿已保存；发布前买家看不到"));
    } catch (e) {
      fail(e);
    }
  };
  const policy = page?.type === "POLICY";
  const publish = async (v: { effectiveAt?: { toISOString(): string }; materialChange?: boolean }) => {
    try {
      await cmsApi.publish(pageId, v.effectiveAt?.toISOString(), page!.version!, policy && !!v.materialChange);
      setPublishing(false);
      done(v.materialChange ? t("已发布；买家站立即更新，重大变更邮件按每分钟额度分批发出") : t("已发布；买家站立即更新（失效失败时最迟 60 秒）"));
    } catch (e) {
      fail(e);
    }
  };
  const restoreInto = (v: CmsPageVersionItem) => {
    form.setFieldsValue({ title: v.title, body: v.body, changeSummary: t("恢复自版本 {{versionNo}}", { versionNo: v.versionNo }) });
    setDirty(true);
  };
  const toggleArchive = async () => {
    try {
      await cmsApi.archive(pageId, page!.status !== "ARCHIVED", page!.version!);
      done(page!.status === "ARCHIVED" ? t("已恢复") : t("已下线"));
    } catch (e) {
      fail(e);
    }
  };

  return (
    <Drawer open width={760} onClose={close} title={page ? `${policy ? "/policies" : "/help"}/${page.slug}` : ""} destroyOnHidden>
      {page && (
        <Space direction="vertical" size="middle" style={{ width: "100%" }}>
          <Typography.Text>
            {t("买家当前版本：")}{page.liveVersionNo ?? t("无")}
            {page.scheduledAt && t("；定时生效：{{time}}", { time: time(page.scheduledAt) })}
            {page.draftVersionNo && t("；草稿：版本 {{draftVersionNo}}", { draftVersionNo: page.draftVersionNo })}
          </Typography.Text>
          <Form
            form={form}
            layout="vertical"
            key={start?.versionNo}
            initialValues={{ title: start?.title, body: start?.body, changeSummary: draft?.changeSummary }}
            onValuesChange={() => setDirty(true)}
          >
            <Form.Item label={t("标题（英文，买家可见）")} name="title" rules={[{ required: true, max: 255 }]}>
              <Input />
            </Form.Item>
            <Form.Item
              label={t("正文")}
              name="body"
              rules={[{ required: true }]}
              extra={
                policy
                  ? t("受限 HTML：只允许 p、h2、h3、ul、ol、li、strong、a、section、div、table 等标签与 class、id、href 等属性；占位符 {{F.returnWindowDays}}（政策事实）、{{legal.entityName}} / {{legal.contactEmail}} / {{legal.address}}（站点配置）；<contact-email subject=\"…\"></contact-email>、<mailing-address subject=\"…\"></mailing-address>。不合法的内容保存时被拒绝。")
                  : t("支持 ## 标题、- 列表、1. 列表、**粗体**、[文字](/orders) 链接；链接只允许站内路径或 https；不支持 HTML。")
              }
            >
              <Input.TextArea rows={policy ? 20 : 14} style={policy ? { fontFamily: "monospace", fontSize: 12 } : undefined} />
            </Form.Item>
            <Form.Item label={t("变更说明")} name="changeSummary" rules={[{ max: 512 }]}>
              <Input />
            </Form.Item>
          </Form>
          <Space>
            <Button onClick={save}>{t("保存草稿")}</Button>
            <Button type="primary" disabled={!draft} onClick={() => setPublishing(true)}>
              {t("发布草稿")}</Button>
            {!policy && (
              <Button danger={page.status !== "ARCHIVED"} onClick={toggleArchive}>
                {page.status === "ARCHIVED" ? t("恢复") : t("下线")}
              </Button>
            )}
          </Space>
          <Table<CmsPageVersionItem>
            rowKey="versionNo"
            size="small"
            pagination={false}
            dataSource={versions}
            columns={[
              { title: t("版本"), dataIndex: "versionNo" },
              { title: t("状态"), dataIndex: "status", render: (s: string) => (s === "PUBLISHED" ? t("已发布") : t("草稿")) },
              { title: t("生效时间"), dataIndex: "effectiveAt", render: time },
              { title: t("重大变更"), dataIndex: "materialChange", render: (m?: boolean) => (m ? <Tag color="orange">{t("已告知买家")}</Tag> : "—") },
              { title: t("发布人"), dataIndex: "publishedBy" },
              { title: t("说明"), dataIndex: "changeSummary" },
              {
                title: t("操作"),
                render: (_, v) => (
                  <Button size="small" type="link" onClick={() => restoreInto(v)}>
                    {t("载入编辑器")}</Button>
                ),
              },
            ]}
          />
        </Space>
      )}
      <Modal title={t("发布草稿")} open={publishing} onCancel={() => setPublishing(false)} footer={null} destroyOnHidden>
        <Form layout="vertical" onFinish={publish}>
          <Form.Item label={t("生效时间（留空立即生效）")} name="effectiveAt">
            <DatePicker showTime style={{ width: "100%" }} />
          </Form.Item>
          {policy && (
            <>
              <Alert
                type="warning"
                showIcon
                style={{ marginBottom: 12 }}
                message={t("政策正文须经律师审阅（docs/legal/review-checklist.md）。Last updated 显示生效日；Terms 生效时自动更新条款版本。")}
              />
              <Form.Item name="materialChange" valuePropName="checked" extra={t("勾选后发布时给所有有账号的买家分批发邮件（写明生效日）。主流做法：重大变更提前 30 天告知。")}>
                <Checkbox>{t("重大变更（邮件告知买家）")}</Checkbox>
              </Form.Item>
            </>
          )}
          <Button type="primary" htmlType="submit">
            {t("确认发布")}</Button>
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
  const [createDirty, setCreateDirty] = useState(false);
  const endCreating = () => {
    setCreateDirty(false);
    setCreating(false);
  };
  const closeCreating = useCloseGuard(createDirty, endCreating);
  const list = useQuery({ queryKey: ["cms-pages"], queryFn: cmsApi.list });

  const create = async (v: { slug: string; title: string; category?: string; sortOrder?: number; body: string }) => {
    try {
      const r = await cmsApi.create(v);
      endCreating();
      setEditing(r.page?.id);
      qc.invalidateQueries({ queryKey: ["cms-pages"] });
    } catch (e) {
      message.error(errorMessage(e, t("创建失败")));
    }
  };

  return (
    <Card
      title={t("帮助中心与政策页")}
      extra={
        tab === "HELP" && (
          <Button type="primary" onClick={() => setCreating(true)}>
            {t("新建文章")}</Button>
        )
      }
    >
      <Tabs
        activeKey={tab}
        onChange={setTab}
        items={[
          { key: "HELP", label: t("帮助文章") },
          { key: "POLICY", label: t("政策页") },
        ]}
      />
      <Table<CmsPageItem>
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 364px)" }}
        loading={list.isPending}
        dataSource={list.data?.filter((p) => (p.type ?? "HELP") === tab)}
        pagination={false}
        columns={[
          { title: t("分组"), dataIndex: "category" },
          { title: t("标题"), dataIndex: "title" },
          { title: t("地址"), dataIndex: "slug", render: (s: string, r) => <code>{r.type === "POLICY" ? "/policies" : "/help"}/{s}</code> },
          { title: t("状态"), dataIndex: "status", render: (s: string) => <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag> },
          { title: t("当前版本"), dataIndex: "liveVersionNo" },
          { title: t("草稿"), dataIndex: "draftVersionNo", render: (v?: number) => (v ? <Tag color="blue">{t("版本")}{" "}{v}</Tag> : "—") },
          { title: t("定时"), dataIndex: "scheduledAt", render: time },
          { title: t("更新时间"), dataIndex: "updatedAt", render: time },
          {
            title: t("操作"),
            render: (_, r) => (
              <Button type="link" size="small" onClick={() => setEditing(r.id)} aria-label={t("编辑 {{slug}}", { slug: r.slug })}>
                {t("编辑")}</Button>
            ),
          },
        ]}
      />
      {editing && <EditDrawer pageId={editing} onClose={() => setEditing(undefined)} />}
      <Modal title={t("新建帮助文章")} open={creating} onCancel={closeCreating} footer={null} destroyOnHidden width={640}>
        <Form layout="vertical" onValuesChange={() => setCreateDirty(true)} onFinish={create}>
          <Form.Item label={t("地址（/help/ 之后的部分）")} name="slug" rules={[{ required: true, pattern: /^[a-z0-9]+(-[a-z0-9]+)*$/, message: t("小写字母、数字与单个连字符") }]}>
            <Input placeholder="track-your-order" />
          </Form.Item>
          <Form.Item label={t("标题（英文）")} name="title" rules={[{ required: true, max: 255 }]}>
            <Input />
          </Form.Item>
          <Form.Item label={t("分组（英文）")} name="category" rules={[{ max: 64 }]}>
            <Input placeholder="Orders" />
          </Form.Item>
          <Form.Item label={t("排序")} name="sortOrder">
            <InputNumber min={0} />
          </Form.Item>
          <Form.Item label={t("正文")} name="body" rules={[{ required: true }]}>
            <Input.TextArea rows={8} />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {t("保存为草稿")}</Button>
        </Form>
      </Modal>
    </Card>
  );
}
