import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Drawer, Form, Input, InputNumber, Select, Space, Switch, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { label } from "../../dict";
import { t } from "../../i18n";
import { BilingualInput, biMax } from "./BilingualInput";
import { LoadError } from "./LoadError";
import { useCloseGuard } from "../../ui/useCloseGuard";
import { KB_CATEGORY, LIMITS, b2bApi, bi, SITE_KB_BLOCKS, isConflict, reasonsOf, siteBlock, useAttempt, time, useB2bPerms, type B2bKbArticle, type KbCategory } from "./b2bApi";

const SLUG = /^[a-z0-9]+(-[a-z0-9]+)*$/;
const CATEGORY_OPTIONS = Object.entries(KB_CATEGORY).map(([value, l]) => ({ value, label: l }));

interface Values {
  code: string;
  category: KbCategory;
  sort: number;
  title: { en: string; zh: string };
  body: { en: string; zh: string };
}

/** 草稿 = 最新版本没发布；站点只显示已发布版本。 */
const hasDraft = (a?: B2bKbArticle) => a?.latest?.status === "DRAFT";

function KbDrawer({ id, canWrite, onClose }: { id?: string; canWrite: boolean; onClose: () => void }) {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [form] = Form.useForm<Values>();
  const [articleId, setArticleId] = useState(id);
  const [busy, setBusy] = useState(false);
  const [reasons, setReasons] = useState<{ key: string; text: string }[]>([]);
  const [dirty, setDirty] = useState(false);
  const attempt = useAttempt();
  // 表单只用新鲜载入的数据做初值（不用缓存）；之后后台刷新不替换表单里的输入
  const q = useQuery({ meta: { silentError: true }, queryKey: ["b2b-kb-article", articleId], queryFn: () => b2bApi.kbGet(articleId!), enabled: !!articleId, staleTime: 0, gcTime: 0 });
  const a = q.data;
  const loading = !!articleId && !(a && q.isFetchedAfterMount);
  const close = useCloseGuard(dirty, onClose);
  const start = a?.latest ?? a?.published;

  const run = async (scope: string, payload: unknown, fn: (key: string) => Promise<B2bKbArticle | unknown>, ok: string) => {
    setBusy(true);
    setReasons([]);
    try {
      const r = await attempt(scope, payload, fn);
      message.success(ok);
      void qc.invalidateQueries({ queryKey: ["b2b-kb"] });
      await qc.invalidateQueries({ queryKey: ["b2b-kb-article"] });
      return r;
    } catch (e) {
      if (isConflict(e)) message.warning(t("内容已被他人修改，刷新后重试"));
      else if (reasonsOf(e).length) setReasons(reasonsOf(e));
      else message.error(errorMessage(e, t("操作失败")));
    } finally {
      setBusy(false);
    }
  };

  const save = async () => {
    const v = await form.validateFields().catch(() => undefined);
    if (!v) return;
    const body = { code: v.code.trim(), category: v.category, sort: v.sort ?? 0, title: v.title, body: v.body };
    const r = (await run(
      articleId ? `save-${articleId}` : "create",
      body,
      (key) => (articleId ? b2bApi.kbSave(articleId, body, key) : b2bApi.kbCreate(body, key)),
      t("草稿已保存；发布前站点看不到"),
    )) as B2bKbArticle | undefined;
    if (r) setDirty(false);
    if (r?.id && !articleId) setArticleId(r.id);
  };

  const setEnabled = (on: boolean) => run(`enabled-${articleId}`, { on }, (key) => b2bApi.kbEnabled(articleId!, on, key), on ? t("已启用") : t("已停用"));

  /** 停用站点占用的文章会让商品页少一个区块，先确认。 */
  const toggle = (on: boolean) => {
    const block = a?.code ? SITE_KB_BLOCKS[a.code] : undefined;
    if (on || !block) {
      void setEnabled(on);
      return;
    }
    modal.confirm({
      title: t("停用站点上的内容"),
      content: t("停用后，商品页不再显示“{{block}}”区块（下次站点发布生效）。确定停用？", { block }),
      okText: t("确认停用"),
      okButtonProps: { danger: true },
      cancelText: t("取消"),
      onOk: () => setEnabled(on),
    });
  };

  const watched = Form.useWatch([], form);
  const block = siteBlock({ code: a?.code ?? watched?.code?.trim(), category: watched?.category ?? a?.category ?? "FAQ" });

  return (
    <Drawer
      open
      width={820}
      destroyOnHidden
      onClose={close}
      title={a ? `${a.code}` : t("新建文章")}
      footer={
        canWrite && (
          <Space wrap>
            <Button loading={busy} disabled={loading} onClick={save}>
              {t("保存草稿")}
            </Button>
            <Button type="primary" loading={busy} disabled={!hasDraft(a) || dirty} onClick={() => run(`publish-${articleId}`, null, (key) => b2bApi.kbPublish(articleId!, key), t("已发布；站点按发布页的计划更新"))}>
              {t("发布草稿")}
            </Button>
            {dirty && <Typography.Text type="secondary">{t("有未保存的修改，先保存才能发布")}</Typography.Text>}
            {a && (
              <Space>
                <Switch
                  checked={!!a.enabled}
                  aria-label={t("启用文章")}
                  checkedChildren={t("启用")}
                  unCheckedChildren={t("停用")}
                  onChange={toggle}
                />
              </Space>
            )}
          </Space>
        )
      }
    >
      {q.isError && !a && <LoadError error={q.error} onRetry={() => void q.refetch()} />}
      {!canWrite && <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t("你只有查看权限，编辑知识库需要 b2b:kb")} />}
      {reasons.length > 0 && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          message={t("现在还不能发布，原因：")}
          description={
            <ul style={{ margin: 0, paddingLeft: 18 }}>
              {reasons.map((r) => (
                <li key={r.key}>{r.text}</li>
              ))}
            </ul>
          }
        />
      )}
      {a && (
        <Typography.Paragraph type="secondary">
          {t("已发布版本：{{published}}；最新版本：{{latest}}（{{state}}）", {
            published: a.published?.versionNo ?? t("无"),
            latest: a.latest?.versionNo ?? "—",
            state: hasDraft(a) ? t("草稿") : t("已发布"),
          })}
          {a.published?.publishedAt && t("，发布于 {{time}}", { time: time(a.published.publishedAt) })}
        </Typography.Paragraph>
      )}
      {!loading && (
        <Form<Values>
          form={form}
          layout="vertical"
          disabled={!canWrite}
          onValuesChange={() => setDirty(true)}
          initialValues={{ code: a?.code, category: a?.category ?? "FAQ", sort: a?.sort ?? 0, title: bi(start?.title), body: bi(start?.body) }}
        >
          <Space wrap align="start" size="large">
            <Form.Item
              label={t("文章编码")}
              name="code"
              rules={[{ required: true, max: LIMITS.kbCode, pattern: SLUG, message: t("小写字母、数字与单个连字符，不超过 {{max}} 个字符", { max: LIMITS.kbCode }) }]}
              extra={a ? t("建后不能改") : undefined}
            >
              <Input disabled={!!a} placeholder="sample-policy" />
            </Form.Item>
            <Form.Item label={t("分类")} name="category" rules={[{ required: true }]}>
              <Select style={{ width: 180 }} options={CATEGORY_OPTIONS} />
            </Form.Item>
            <Form.Item label={t("排序")} name="sort">
              <InputNumber precision={0} />
            </Form.Item>
          </Space>
          <Typography.Paragraph type={block ? undefined : "secondary"}>{block ? t("发布后显示在站点：{{block}}", { block }) : t("不显示在站点，只供聊天与询盘使用")}</Typography.Paragraph>
          <Form.Item label={t("标题")} name="title" rules={[biMax(LIMITS.kbTitle)]}>
            <BilingualInput label={t("标题")} />
          </Form.Item>
          <Form.Item label={t("正文")} name="body" rules={[biMax(LIMITS.kbBody)]}>
            <BilingualInput label={t("正文")} multiline rows={12} />
          </Form.Item>
        </Form>
      )}
    </Drawer>
  );
}

/** AI 接待系统提示的水位（设计 22-B2B 贸易站 §7.4）：过线就该改成先检索再回答。 */
function PromptSizeBar() {
  const q = useQuery({ meta: { silentError: true }, queryKey: ["b2b-kb", "prompt-size"], queryFn: b2bApi.kbPromptSize });
  const s = q.data;
  if (!s?.limit) return null;
  return (
    <Alert
      type={s.over ? "warning" : "info"}
      showIcon
      style={{ marginBottom: 16 }}
      message={t("AI 接待的系统提示约 {{total}} token，提示线 {{limit}}", { total: s.total!.toLocaleString("en-US"), limit: s.limit.toLocaleString("en-US") })}
      description={
        <>
          <div>
            {t("已发布目录 {{items}} 个商品约 {{catalog}}，知识库 {{articles}} 篇约 {{kb}}，固定说明约 {{instructions}}。", {
              items: s.itemCount,
              catalog: s.catalog!.toLocaleString("en-US"),
              articles: s.articleCount,
              kb: s.articles!.toLocaleString("en-US"),
              instructions: s.instructions!.toLocaleString("en-US"),
            })}
          </div>
          <div>{s.over ? t("已超过提示线：应改为先检索再回答，联系开发；在此之前先精简英文描述与文章。") : t("估算：英文字符每 4 个算 1 token；只算已发布的英文内容，修改后约 1 分钟更新。")}</div>
        </>
      }
    />
  );
}

/** B2B 知识库（步 2、3 的聊天与询盘用）：b2b:listing 或 b2b:kb 可看，只有 b2b:kb 能写；保存只存草稿，发布才上站。 */
export function KbPage() {
  const perms = useB2bPerms();
  const [category, setCategory] = useState<string>();
  const [editing, setEditing] = useState<string | "new">();
  const q = useQuery({ meta: { silentError: true }, queryKey: ["b2b-kb", category], queryFn: () => b2bApi.kbList(category) });

  return (
    <Card
      title={t("知识库")}
      extra={
        perms.canKb && (
          <Button type="primary" onClick={() => setEditing("new")}>
            {t("新建文章")}
          </Button>
        )
      }
    >
      <Space style={{ marginBottom: 16 }}>
        <Select allowClear aria-label={t("分类")} placeholder={t("分类")} style={{ width: 200 }} value={category} options={CATEGORY_OPTIONS} onChange={setCategory} />
      </Space>
      <PromptSizeBar />
      {q.isError && <LoadError error={q.error} onRetry={() => void q.refetch()} />}
      <Table<B2bKbArticle>
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 440px)" }}
        loading={q.isPending}
        dataSource={q.data ?? []}
        pagination={false}
        columns={[
          { title: t("文章编码"), dataIndex: "code", render: (s: string) => <code>{s}</code> },
          { title: t("分类"), dataIndex: "category", render: (c: string) => label(KB_CATEGORY, c) },
          {
            title: t("标题"),
            render: (_, r) => (
              <div>
                <div>{(r.latest ?? r.published)?.title?.zh || "—"}</div>
                <div style={{ color: "var(--ant-color-text-secondary, #666)" }}>{(r.latest ?? r.published)?.title?.en || "—"}</div>
              </div>
            ),
          },
          { title: t("站点"), render: (_, r) => (siteBlock(r) ? <Tag color="green">{t("显示在站点")}</Tag> : <Tag>{t("不显示在站点")}</Tag>) },
          { title: t("已发布版本"), render: (_, r) => r.published?.versionNo ?? "—" },
          { title: t("草稿"), render: (_, r) => (hasDraft(r) ? <Tag color="blue">{t("版本")} {r.latest?.versionNo}</Tag> : "—") },
          { title: t("启用"), dataIndex: "enabled", render: (e?: boolean) => (e ? t("启用") : t("停用")) },
          {
            title: t("操作"),
            render: (_, r) => (
              <Button type="link" size="small" onClick={() => setEditing(r.id)} aria-label={t("编辑 {{slug}}", { slug: r.code ?? "" })}>
                {perms.canKb ? t("编辑") : t("查看")}
              </Button>
            ),
          },
        ]}
      />
      {editing && <KbDrawer id={editing === "new" ? undefined : editing} canWrite={perms.canKb} onClose={() => setEditing(undefined)} />}
    </Card>
  );
}
