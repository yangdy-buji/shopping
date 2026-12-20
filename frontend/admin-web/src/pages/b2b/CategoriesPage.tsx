import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Drawer, Form, Input, InputNumber, Popconfirm, Select, Switch, Table, Tag, Tooltip, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { catalogApi } from "../../api";
import { t } from "../../i18n";
import { BilingualInput, biMax } from "./BilingualInput";
import { CoverInput } from "./ImageUpload";
import { LoadError } from "./LoadError";
import { Thumb } from "./Thumb";
import { useCloseGuard } from "../../ui/useCloseGuard";
import { CONFLICT_TEXT, LIMITS, b2bApi, bi, isConflict, useAttempt, useB2bPerms, type B2bCategory, type B2bCategorySave } from "./b2bApi";

const SLUG = /^[a-z0-9]+(-[a-z0-9]+)*$/;

/** 类目完整 = 名称、简介、封面替代文本双语齐且有封面（与后端 CategoryRules 一致）；不完整的类目不能发布进去，也不上站。 */
export const categoryComplete = (c: B2bCategory) =>
  !!(c.name?.en?.trim() && c.name?.zh?.trim() && c.intro?.en?.trim() && c.intro?.zh?.trim() && c.coverAlt?.en?.trim() && c.coverAlt?.zh?.trim() && c.coverKey?.trim());

interface Values {
  slug: string;
  name: { en: string; zh: string };
  intro: { en: string; zh: string };
  coverKey?: string;
  coverAlt: { en: string; zh: string };
  sort: number;
  categoryIds: string[];
}

function flatLeaves(nodes: { categoryId?: string; name?: string; leaf?: boolean; children?: unknown[] }[] | undefined, out: { value: string; label: string }[] = []) {
  for (const n of nodes ?? []) {
    if (n.leaf && n.categoryId) out.push({ value: n.categoryId, label: `${n.name ?? ""}（#${n.categoryId}）` });
    flatLeaves(n.children as typeof nodes, out);
  }
  return out;
}

/** 产品库类目编号 → 名称（含非叶子），列表里显示绑定的类目名称用。 */
function nameMap(nodes: { categoryId?: string; name?: string; children?: unknown[] }[] | undefined, out = new Map<string, string>()) {
  for (const n of nodes ?? []) {
    if (n.categoryId && n.name) out.set(n.categoryId, n.name);
    nameMap(n.children as typeof nodes, out);
  }
  return out;
}

const valuesOf = (c?: B2bCategory): Values => ({
  slug: c?.slug ?? "",
  name: bi(c?.name),
  intro: bi(c?.intro),
  coverKey: c?.coverKey ?? "",
  coverAlt: bi(c?.coverAlt),
  sort: c?.sort ?? 0,
  categoryIds: c?.categoryIds ?? [],
});

function CategoryDrawer({ categoryId, onClose }: { categoryId?: string; onClose: () => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const perms = useB2bPerms();
  const [form] = Form.useForm<Values>();
  const [busy, setBusy] = useState(false);
  const [conflict, setConflict] = useState(false);
  const [dirty, setDirty] = useState(false);
  const [formKey, setFormKey] = useState(0);
  const attempt = useAttempt();
  // 编辑时从服务端新鲜读一次（不用表格行的旧数据），内容与版本来自同一份；冲突后由用户选择“加载最新”
  const fresh = useQuery({ meta: { silentError: true }, queryKey: ["b2b-categories-fresh", categoryId], queryFn: b2bApi.categories, enabled: !!categoryId, staleTime: 0, gcTime: 0 });
  const [snap, setSnap] = useState<B2bCategory>();
  const found = fresh.data?.find((c) => c.id === categoryId);
  if (!snap && found && fresh.isFetchedAfterMount) setSnap(found);
  const category = snap;
  const loading = !!categoryId && !snap;
  const missing = !!categoryId && !snap && fresh.isFetchedAfterMount && !fresh.isError && !found;
  const close = useCloseGuard(dirty, onClose);
  const coverAlt = Form.useWatch("coverAlt", form);
  const name = Form.useWatch("name", form);
  const backend = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories, enabled: perms.canPickProduct, retry: false });
  const leaves = flatLeaves(backend.data);

  const save = async () => {
    const v = await form.validateFields().catch(() => undefined);
    if (!v) return;
    const body: B2bCategorySave = {
      version: category?.version,
      slug: v.slug.trim(),
      name: v.name,
      intro: v.intro,
      coverKey: v.coverKey?.trim() ?? "",
      coverAlt: v.coverAlt,
      sort: v.sort ?? 0,
      categoryIds: v.categoryIds ?? [],
    };
    setBusy(true);
    try {
      // 新建还是更新只看有没有 categoryId，不看数据是否载入成功
      await (categoryId
        ? attempt(`update-${categoryId}`, body, (key) => b2bApi.updateCategory(categoryId, body, key))
        : attempt("create", body, (key) => b2bApi.createCategory(body, key)));
      message.success(t("已保存"));
      await qc.invalidateQueries({ queryKey: ["b2b-categories"] });
      onClose();
    } catch (e) {
      if (isConflict(e)) {
        setConflict(true);
        void qc.invalidateQueries({ queryKey: ["b2b-categories"] });
      } else message.error(errorMessage(e, t("操作失败")));
    } finally {
      setBusy(false);
    }
  };

  const reload = async () => {
    const latest = await fresh.refetch();
    const c = latest.data?.find((x) => x.id === categoryId);
    if (c) {
      setSnap(c);
      form.setFieldsValue(valuesOf(c));
    }
    setConflict(false);
    setDirty(false);
    setFormKey((k) => k + 1);
  };

  return (
    <Drawer
      open
      width={720}
      destroyOnHidden
      onClose={close}
      title={categoryId ? t("编辑展示类目") : t("新建展示类目")}
      footer={
        <Button type="primary" loading={busy} disabled={loading} onClick={save}>
          {t("保存")}
        </Button>
      }
    >
      {conflict && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          message={CONFLICT_TEXT()}
          description={t("你的输入还在页面上，没有丢。可以先把需要的内容复制出来，再载入最新版本。")}
          action={
            <Button size="small" onClick={reload}>
              {t("加载最新（丢弃我的修改）")}
            </Button>
          }
        />
      )}
      {missing && <Alert type="warning" showIcon style={{ marginBottom: 16 }} message={t("这个类目已不存在，请关闭后刷新列表")} />}
      {fresh.isError && !category && <LoadError error={fresh.error} onRetry={() => void fresh.refetch()} />}
      {!loading && (
      <Form<Values>
        key={formKey}
        form={form}
        layout="vertical"
        onValuesChange={() => setDirty(true)}
        initialValues={valuesOf(category)}
      >
        <Form.Item
          label={t("链接名（slug）")}
          name="slug"
          rules={[{ required: true, max: LIMITS.categorySlug, pattern: SLUG, message: t("小写字母、数字与单个连字符，不超过 {{max}} 个字符", { max: LIMITS.categorySlug }) }]}
        >
          <Input placeholder="drinkware" />
        </Form.Item>
        <Form.Item label={t("名称")} name="name" rules={[biMax(LIMITS.categoryName)]}>
          <BilingualInput label={t("名称")} />
        </Form.Item>
        <Form.Item label={t("简介")} name="intro" rules={[biMax(LIMITS.categoryIntro)]}>
          <BilingualInput label={t("简介")} multiline />
        </Form.Item>
        <Form.Item label={t("封面")} name="coverKey" rules={[{ max: 255 }]}>
          <CoverInput label={t("封面")} alt={coverAlt?.zh || coverAlt?.en || name?.zh || name?.en || t("封面")} savedKey={category?.coverKey} savedUrl={category?.coverUrl} />
        </Form.Item>
        <Form.Item label={t("封面替代文本")} name="coverAlt" rules={[biMax(LIMITS.alt)]}>
          <BilingualInput label={t("封面替代文本")} />
        </Form.Item>
        <Form.Item label={t("排序")} name="sort">
          <InputNumber precision={0} />
        </Form.Item>
        <Form.Item label={t("绑定产品库叶子类目")} name="categoryIds" extra={t("新建“同时建产品”的商品时，产品挂在这里绑定的类目下；没有产品库权限时直接填类目编号")}>
          {perms.canPickProduct && leaves.length > 0 ? (
            <Select mode="multiple" aria-label={t("绑定产品库叶子类目")} options={leaves} optionFilterProp="label" />
          ) : (
            <Select mode="tags" aria-label={t("绑定产品库叶子类目")} tokenSeparators={[",", " "]} open={false} />
          )}
        </Form.Item>
      </Form>
      )}
      <Typography.Paragraph type="secondary">{t("类目名称、简介、封面、封面替代文本需中英文齐全，才算完整；不完整的类目可以保存，但不能发布进去，也不会上站。")}</Typography.Paragraph>
    </Drawer>
  );
}

/** B2B 展示类目（权限 b2b:listing）：与产品库叶子类目绑定；启用 / 停用单独操作。 */
export function B2bCategoriesPage() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const q = useQuery({ meta: { silentError: true }, queryKey: ["b2b-categories"], queryFn: b2bApi.categories });
  const [editing, setEditing] = useState<string | "new">();
  // 绑定类目显示名称：类目树要产品库权限，没有或查不到时退回编号
  const perms = useB2bPerms();
  const backend = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories, enabled: perms.canPickProduct, retry: false });
  const names = nameMap(backend.data);

  const attempt = useAttempt();
  const toggle = async (c: B2bCategory, enabled: boolean) => {
    try {
      await attempt(`enabled-${c.id}`, { enabled, v: c.version }, (key) => b2bApi.setCategoryEnabled(c.id!, enabled, c.version!, key));
      message.success(enabled ? t("已启用") : t("已停用"));
    } catch (e) {
      message.error(isConflict(e) ? CONFLICT_TEXT() : errorMessage(e, t("操作失败")));
    } finally {
      void qc.invalidateQueries({ queryKey: ["b2b-categories"] });
    }
  };

  return (
    <Card
      title={t("展示类目")}
      extra={
        <Button type="primary" onClick={() => setEditing("new")}>
          {t("新建展示类目")}
        </Button>
      }
    >
      {q.isError && <LoadError error={q.error} onRetry={() => void q.refetch()} />}
      <Typography.Paragraph type="secondary">
        {t("首页的类目方块：内置的 5 个类目（gifts-crafts、party、home、apparel、beauty）用站点固定文案，这里改名称、简介不会改变方块；首页的场景卡片与“浏览五个产品入口”标题也是固定文案，新增或停用类目不会跟着变。目录页、商品页与首页精选用这里的内容，新增的类目方块按这里的名称、简介显示。")}
      </Typography.Paragraph>
      <Table<B2bCategory>
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 314px)" }}
        loading={q.isPending}
        dataSource={q.data ?? []}
        pagination={false}
        columns={[
          { title: t("链接名"), dataIndex: "slug", render: (s: string) => <code>{s}</code> },
          {
            title: t("名称"),
            render: (_, r) => (
              <div>
                <div>{r.name?.zh || "—"}</div>
                <div style={{ color: "var(--ant-color-text-secondary, #666)" }}>{r.name?.en || "—"}</div>
              </div>
            ),
          },
          { title: t("封面"), render: (_, r) => <Thumb url={r.coverUrl} alt={r.coverAlt?.zh || r.coverAlt?.en || r.name?.zh || r.name?.en || t("封面")} /> },
          { title: t("完整性"), render: (_, r) => (categoryComplete(r) ? <Tag color="green">{t("完整")}</Tag> : <Tag color="warning">{t("不完整")}</Tag>) },
          {
            title: t("绑定类目"),
            dataIndex: "categoryIds",
            render: (ids?: string[]) =>
              ids?.length
                ? ids.map((i, n) => (
                    <span key={i}>
                      {n > 0 && "、"}
                      {names.has(i) ? (
                        <Tooltip title={`#${i}`}>
                          <span>{names.get(i)}</span>
                        </Tooltip>
                      ) : (
                        `#${i}`
                      )}
                    </span>
                  ))
                : "—",
          },
          { title: t("排序"), dataIndex: "sort" },
          {
            title: t("启用"),
            render: (_, r) => (
              <Popconfirm
                title={r.enabled ? t("停用后站点下次发布撤下这个类目；仍有已发布商品时会被拒绝。") : t("启用这个类目？")}
                okText={t("确认")}
                cancelText={t("取消")}
                onConfirm={() => toggle(r, !r.enabled)}
              >
                <Switch checked={!!r.enabled} aria-label={t("启用 {{slug}}", { slug: r.slug ?? "" })} checkedChildren={t("启用")} unCheckedChildren={t("停用")} />
              </Popconfirm>
            ),
          },
          {
            title: t("操作"),
            render: (_, r) => (
              <Button type="link" size="small" onClick={() => setEditing(r.id)} aria-label={t("编辑 {{slug}}", { slug: r.slug ?? "" })}>
                {t("编辑")}
              </Button>
            ),
          },
        ]}
      />
      {editing && <CategoryDrawer categoryId={editing === "new" ? undefined : editing} onClose={() => setEditing(undefined)} />}
    </Card>
  );
}
