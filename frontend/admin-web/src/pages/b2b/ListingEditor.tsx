import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage, newIdempotencyKey } from "@yuanyuan/api-client";
import { Alert, App, Drawer, Form, Input, InputNumber, Modal, Radio, Select, Space, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useEffect, useRef, useState } from "react";
import { catalogApi } from "../../api";
import { label } from "../../dict";
import { t } from "../../i18n";
import { BilingualInput, BilingualLines, biMax, linesMax } from "./BilingualInput";
import { UploadButton } from "./ImageUpload";
import { Thumb } from "./Thumb";
import { TradePanel } from "./TradePanel";
import { LoadError } from "./LoadError";
import { useCloseGuard } from "./useCloseGuard";
import { planMerge, stillApplies, warningLabel, type Lang, type Patch } from "./translateDraft";
import {
  LIMITS,
  LISTING_STATUS,
  LISTING_STATUS_COLOR,
  b2bApi,
  bi,
  biList,
  isConflict,
  useAttempt,
  productSearch,
  reasonsOf,
  useB2bPerms,
  type B2bListing,
  type B2bListingSave,
  type B2bMedia,
  type ProductItem,
} from "./b2bApi";

const altOf = (a?: { en?: string; zh?: string }) => a?.zh || a?.en || "";
/** 系统自动下架写的原因代码（运营填的原因原样显示）。 */
const systemReason = (code: string) => (code === "PRODUCT_BLOCKED" ? t("关联产品已封禁，系统自动下架") : code);
const SLUG = /^[a-z0-9]+(-[a-z0-9]+)*$/;

type Content = NonNullable<B2bListingSave["content"]>;

interface FormValues {
  categoryId?: string;
  refNo?: string;
  slug?: string;
  sort?: number;
  mode?: "pick" | "new";
  picked?: string[];
  productTitleEn?: string;
  backendCategoryId?: string;
  content: NonNullable<B2bListingSave["content"]>;
  media: B2bMedia[];
}

const emptyContent = (): FormValues["content"] => ({
  title: bi(),
  shortText: bi(),
  description: bi(),
  badge: bi(),
  highlights: biList(),
  tags: biList(),
  useCases: bi(),
  specs: [],
  customization: bi(),
  customOptions: biList(),
  packaging: biList(),
  moq: bi(),
  sample: bi(),
  leadTime: bi(),
  documents: bi(),
  ingredients: bi(),
  variants: [],
  detailImages: [],
});

function initialValues(l?: B2bListing): FormValues {
  if (!l) return { sort: 0, mode: "new", content: emptyContent(), media: [] };
  const c = l.content ?? {};
  return {
    categoryId: l.categoryId,
    refNo: l.refNo,
    slug: l.slug,
    sort: l.sort ?? 0,
    content: {
      ...emptyContent(),
      ...c,
      title: bi(c.title),
      shortText: bi(c.shortText),
      description: bi(c.description),
      badge: bi(c.badge),
      highlights: biList(c.highlights),
      tags: biList(c.tags),
      useCases: bi(c.useCases),
      specs: (c.specs ?? []).map((s) => ({ name: bi(s.name), value: bi(s.value) })),
      customization: bi(c.customization),
      customOptions: biList(c.customOptions),
      packaging: biList(c.packaging),
      moq: bi(c.moq),
      sample: bi(c.sample),
      leadTime: bi(c.leadTime),
      documents: bi(c.documents),
      ingredients: bi(c.ingredients),
      variants: (c.variants ?? []).map((x) => ({ productId: x.productId, name: bi(x.name), code: x.code ?? "", imageKey: x.imageKey ?? "" })),
      detailImages: (c.detailImages ?? []).map((m) => ({ objectKey: m.objectKey ?? "", alt: bi(m.alt) })),
    },
    media: (l.media ?? []).map((m) => ({ objectKey: m.objectKey ?? "", alt: bi(m.alt) })),
  };
}

const biField = (name: string[], label: string, max: number, extra?: { multiline?: boolean; rows?: number; help?: string }) => (
  <Form.Item label={label} name={name} rules={[biMax(max)]} extra={extra?.help} required={false}>
    <BilingualInput label={label} multiline={extra?.multiline} rows={extra?.rows} />
  </Form.Item>
);
const linesField = (name: string[], label: string) => (
  <Form.Item label={label} name={name} rules={[linesMax(LIMITS.lineItems, LIMITS.line)]} extra={t("一行一条，每种语言最多 {{n}} 条", { n: LIMITS.lineItems })}>
    <BilingualLines label={label} />
  </Form.Item>
);
/** 定制服务与起订量数字：站点商品页有值才显示（b2b-#41 / #15），标明，免得运营以为空着也会出现。 */
const ON_SITE_IF_FILLED = () => t("填了就显示在站点商品页，空着不显示");
const Section = ({ children }: { children: string }) => (
  <Typography.Title level={5} style={{ marginTop: 16 }}>
    {children}
  </Typography.Title>
);

/** 后台叶子类目 id → 名称（有产品库权限才查得到；没有就显示 id）。 */
function flattenNames(nodes: { categoryId?: string; name?: string; children?: unknown[] }[] | undefined, out: Record<string, string> = {}) {
  for (const n of nodes ?? []) {
    if (n.categoryId) out[n.categoryId] = n.name ?? n.categoryId;
    flattenNames(n.children as typeof nodes, out);
  }
  return out;
}

/**
 * 展示商品编辑抽屉（新建 / 编辑）。发布按钮与列表里的状态都按 GET /check（与发布同一判定）；已保存内容才参与判定，
 * 所以有未保存修改时发布置灰。版本冲突不丢本地输入，只提示并让用户选择是否载入最新。
 */
export function ListingEditor({ listingId, onClose, onSaved }: { listingId?: string; onClose: () => void; onSaved?: () => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const perms = useB2bPerms();
  const [id, setId] = useState(listingId);
  const [dirty, setDirty] = useState(false);
  const [conflict, setConflict] = useState(false);
  const [busy, setBusy] = useState(false);
  const [formKey, setFormKey] = useState(0);
  const [publishReasons, setPublishReasons] = useState<{ key: string; text: string }[]>([]);
  const [unpublishing, setUnpublishing] = useState(false);
  const [reason, setReason] = useState("");
  const [previews, setPreviews] = useState<Record<string, string>>({});
  const [translating, setTranslating] = useState(false);
  // 机器翻译填进表单的字段（保存或载入最新后清掉）；待确认覆盖的字段
  const [machine, setMachine] = useState<string[]>([]);
  // 译文里数字对不上、或看起来没译成目标语言的字段（后端给的警告）
  const [checks, setChecks] = useState<{ numbers: string[]; languages: string[] }>({ numbers: [], languages: [] });
  const [overwrite, setOverwrite] = useState<{ patches: Patch[]; snapshot: Content; from: Lang } | undefined>();
  // 翻译请求令牌：重新载入、保存、换商品、关抽屉都会作废还在路上的翻译回复
  const translateToken = useRef(0);
  useEffect(() => {
    translateToken.current += 1;
    return () => {
      translateToken.current += 1;
    };
  }, [id]);
  const [picked, setPicked] = useState<ProductItem[]>([]);
  const [found, setFound] = useState<ProductItem[]>([]);
  const requestId = useRef(newIdempotencyKey());
  const [form] = Form.useForm<FormValues>();

  const attempt = useAttempt();
  // 编辑器里的内容与版本只来自同一次“新鲜载入”（snap）：不用缓存、后台刷新来了更新的版本也不静默替换（保存时让后端判冲突）
  const fresh = { staleTime: 0, gcTime: 0 } as const;
  const [snap, setSnap] = useState<B2bListing>();
  const listing = useQuery({ meta: { silentError: true }, queryKey: ["b2b-listing", id], queryFn: () => b2bApi.listing(id!), enabled: !!id, ...fresh });
  if (!snap && listing.data && listing.isFetchedAfterMount) setSnap(listing.data);
  const check = useQuery({ meta: { silentError: true }, queryKey: ["b2b-listing-check", id], queryFn: () => b2bApi.check(id!), enabled: !!id && !!snap, ...fresh });
  const categories = useQuery({ queryKey: ["b2b-categories"], queryFn: b2bApi.categories });
  const backend = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories, enabled: perms.canPickProduct, retry: false });
  const names = flattenNames(backend.data);

  const cur = snap;
  const version = cur?.version;
  const status = cur?.status;
  const isNew = !id;
  const mode = Form.useWatch("mode", form) ?? "new";
  const categoryId = Form.useWatch("categoryId", form);
  const boundIds = categories.data?.find((c) => c.id === categoryId)?.categoryIds ?? [];

  const refresh = async () => {
    void qc.invalidateQueries({ queryKey: ["b2b-listings"] });
    await Promise.all([qc.invalidateQueries({ queryKey: ["b2b-listing"] }), qc.invalidateQueries({ queryKey: ["b2b-listing-check"] })]);
    onSaved?.();
  };

  /** 统一的写操作收口：冲突提示并保留输入；不能发布时列原因；其余直接展示后端文案。 */
  const act = async (fn: () => Promise<unknown>, ok: string): Promise<boolean> => {
    setBusy(true);
    try {
      await fn();
      setConflict(false);
      setPublishReasons([]);
      message.success(ok);
      return true;
    } catch (e) {
      if (isConflict(e)) setConflict(true);
      else if (reasonsOf(e).length) setPublishReasons(reasonsOf(e));
      else message.error(errorMessage(e, t("操作失败")));
      return false;
    } finally {
      setBusy(false);
    }
  };

  const save = async () => {
    let v: FormValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const familyIds = new Set(picked.map((p) => p.familyId));
    if (isNew && mode === "pick" && (picked.length === 0 || familyIds.size > 1)) {
      message.error(picked.length === 0 ? t("请选择产品") : t("所选产品须属于同一款"));
      return;
    }
    const body: B2bListingSave = {
      version: isNew ? undefined : version,
      familyId: isNew ? picked[0]?.familyId : cur?.familyId,
      productIds: isNew ? picked.map((p) => p.productId!) : cur?.productIds,
      refNo: v.refNo!.trim(),
      slug: v.slug!.trim(),
      categoryId: v.categoryId!,
      sort: v.sort ?? 0,
      content: { ...v.content, moqQty: v.content.moqQty ?? undefined },
      media: v.media ?? [],
    };
    const ok = await act(async () => {
      if (!isNew) {
        setSnap(await attempt(`update-${id}`, body, (key) => b2bApi.updateListing(id!, body, key)));
      } else {
        const withProduct = { requestId: requestId.current, backendCategoryId: v.backendCategoryId!, productTitleEn: v.productTitleEn!.trim(), listing: body };
        const created =
          mode === "pick"
            ? await attempt("create", body, (key) => b2bApi.createListing(body, key))
            : await attempt("create-with-product", withProduct, (key) => b2bApi.createWithProduct(withProduct, key));
        setSnap(undefined);
        setId(created.id);
      }
    }, isNew ? t("已创建草稿") : t("已保存"));
    if (ok) {
      await refresh();
      setDirty(false);
      setMachine([]);
      setChecks({ numbers: [], languages: [] });
      translateToken.current += 1;
      setTranslating(false);
      setOverwrite(undefined);
    }
  };

  /**
   * 把翻译草稿写进表单（只改目标语言一侧）；不保存，保存仍由人点。每处只在“点击翻译时的快照”与现在的表单在这一处一致时才套用，
   * 等待期间被改过的跳过并告诉用户。
   */
  const applyPatches = (patches: Patch[], snapshot: Content, from: Lang) => {
    const live = form.getFieldValue("content") as Content;
    const ok = patches.filter((p) => stillApplies(p, snapshot, live, from));
    const skipped = patches.filter((p) => !ok.includes(p));
    const f = form as unknown as { getFieldValue: (n: string[]) => unknown; setFieldValue: (n: string[], v: unknown) => void };
    for (const p of ok) {
      // 路径是运行时拼出来的，绕开表单字段名的静态类型
      const path = ["content", ...p.path] as string[];
      const cur = (f.getFieldValue(path) ?? {}) as { en?: string | string[]; zh?: string | string[] };
      f.setFieldValue(path, { ...cur, [p.lang]: p.value });
    }
    if (ok.length) {
      setMachine((m) => [...m, ...ok.map((p) => p.label).filter((l) => !m.includes(l))]);
      setDirty(true);
    }
    if (skipped.length) message.warning(t("翻译期间你改动过，以下部分未套用：{{fields}}", { fields: skipped.map((p) => p.label).join("、") }));
  };

  const translate = async (from: Lang, to: Lang) => {
    const snapshot = structuredClone(form.getFieldValue("content") as Content);
    const body = { content: { ...snapshot, moqQty: snapshot.moqQty ?? undefined }, from, to };
    const token = ++translateToken.current;
    setTranslating(true);
    try {
      const r = await attempt(`translate-${from}-${to}`, body, (key) => b2bApi.translate(body, key));
      if (token !== translateToken.current) return;
      const plan = planMerge(snapshot, r.content ?? {}, to);
      setChecks({
        numbers: (r.numberWarnings ?? []).map((k) => warningLabel(k, snapshot)),
        languages: (r.languageWarnings ?? []).map((k) => warningLabel(k, snapshot)),
      });
      applyPatches(plan.fill, snapshot, from);
      if (plan.overwrite.length) setOverwrite({ patches: plan.overwrite, snapshot, from });
      else if (!plan.fill.length) message.info(t("没有需要翻译的文字，或译文与现有内容相同"));
    } catch (e) {
      if (token === translateToken.current) message.error(errorMessage(e, t("AI 翻译暂时不可用，请手动填写")));
    } finally {
      if (token === translateToken.current) setTranslating(false);
    }
  };

  const publish = async () => {
    if (await act(async () => setSnap(await attempt(`publish-${id}`, { version }, (key) => b2bApi.publishListing(id!, version!, key))), t("已发布；站点按发布页的计划更新"))) await refresh();
  };
  const unpublish = async () => {
    const r = reason.trim();
    if (await act(async () => setSnap(await attempt(`unpublish-${id}`, { version, r }, (key) => b2bApi.unpublishListing(id!, version!, r, key))), t("已下架"))) {
      setUnpublishing(false);
      setReason("");
      await refresh();
    }
  };
  const reload = async () => {
    const latest = await listing.refetch();
    if (latest.data) {
      setSnap(latest.data);
      form.setFieldsValue(initialValues(latest.data));
    }
    void qc.invalidateQueries({ queryKey: ["b2b-listing-check", id] });
    setConflict(false);
    setPublishReasons([]);
    setDirty(false);
    setMachine([]);
    setChecks({ numbers: [], languages: [] });
    translateToken.current += 1;
    setTranslating(false);
    setOverwrite(undefined);
    setFormKey((k) => k + 1);
  };

  // 提交被拒时后端给的原因优先（保存已发布内容被拒、发布与判定竞争）；否则用已保存内容的判定，有未保存修改时判定已过期不显示
  const reasons = publishReasons.length ? publishReasons : dirty ? [] : (check.data?.reasons ?? []);
  const canPublish = !isNew && status !== "PUBLISHED" && !dirty && !!check.data?.ok;
  const loading = !!id && !cur;
  const close = useCloseGuard(dirty, onClose);

  return (
    <Drawer
      open
      width={980}
      destroyOnHidden
      onClose={close}
      title={
        isNew ? (
          t("新建展示商品")
        ) : (
          <Space>
            {cur?.refNo ?? ""}
            {status && <Tag color={LISTING_STATUS_COLOR[status]}>{label(LISTING_STATUS, status)}</Tag>}
          </Space>
        )
      }
      footer={
        <Space wrap>
          <Button type={isNew ? "primary" : "default"} loading={busy} disabled={loading} onClick={save}>
            {isNew ? t("创建草稿") : status === "PUBLISHED" ? t("保存修改") : t("保存草稿")}
          </Button>
          {!isNew && status !== "PUBLISHED" && (
            <Button type="primary" loading={busy} disabled={!canPublish} onClick={publish}>
              {t("发布")}
            </Button>
          )}
          {!isNew && status === "PUBLISHED" && (
            <Button danger disabled={dirty} onClick={() => setUnpublishing(true)}>
              {t("下架")}
            </Button>
          )}
          {dirty && !isNew && <Typography.Text type="secondary">{t("有未保存的修改，先保存才能发布或下架")}</Typography.Text>}
        </Space>
      }
    >
      {conflict && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          message={t("内容已被他人修改，刷新后重试")}
          description={t("你的输入还在页面上，没有丢。可以先把需要的内容复制出来，再载入最新版本。")}
          action={
            <Button size="small" onClick={reload}>
              {t("载入最新版本（丢弃我的修改）")}
            </Button>
          }
        />
      )}
      {!isNew && reasons.length > 0 && (status !== "PUBLISHED" || publishReasons.length > 0) && (
        <Alert
          type="info"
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
      {status === "UNPUBLISHED" && cur?.unpublishReason && <Alert type="warning" showIcon style={{ marginBottom: 16 }} message={t("下架原因：{{reason}}", { reason: systemReason(cur.unpublishReason) })} />}
      {listing.isError && !cur && <LoadError error={listing.error} onRetry={() => void listing.refetch()} />}
      {check.isError && !isNew && <Alert type="warning" showIcon style={{ marginBottom: 16 }} message={t("发布判定加载失败，暂时不能发布")} action={<Button size="small" onClick={() => void check.refetch()}>{t("重试")}</Button>} />}
      {!loading && (
        <Form<FormValues>
          key={`${id ?? "new"}-${formKey}`}
          form={form}
          layout="vertical"
          initialValues={initialValues(cur)}
          onValuesChange={() => setDirty(true)}
        >
          <Section>{t("基本信息")}</Section>
          <Space wrap align="start" size="large">
            <Form.Item label={t("展示类目")} name="categoryId" rules={[{ required: true, message: t("请选择类目") }]} style={{ minWidth: 220 }}>
              <Select
                options={(categories.data ?? []).map((c) => ({ value: c.id, label: `${c.name?.zh || c.name?.en || c.slug}${c.enabled ? "" : t("（已停用）")}` }))}
                placeholder={t("选择类目")}
              />
            </Form.Item>
            <Form.Item label={t("编号")} name="refNo" rules={[{ required: true, whitespace: true, max: LIMITS.refNo, message: t("必填，不超过 {{max}} 个字符", { max: LIMITS.refNo }) }]}>
              <Input />
            </Form.Item>
            <Form.Item
              label={t("链接名（slug）")}
              name="slug"
              rules={[{ required: true, max: LIMITS.slug, pattern: SLUG, message: t("小写字母、数字与单个连字符，不超过 {{max}} 个字符", { max: LIMITS.slug }) }]}
              extra={cur?.firstPublishedAt ? t("首次发布后不能再改，对外链接固定") : undefined}
            >
              <Input disabled={!!cur?.firstPublishedAt} placeholder="canvas-pouch" />
            </Form.Item>
            <Form.Item label={t("排序")} name="sort">
              <InputNumber precision={0} />
            </Form.Item>
          </Space>

          {isNew ? (
            <>
              {perms.canPickProduct && (
                <Form.Item label={t("产品来源")} name="mode">
                  <Radio.Group
                    options={[
                      { value: "new", label: t("新建产品") },
                      { value: "pick", label: t("从产品库选款") },
                    ]}
                  />
                </Form.Item>
              )}
              {mode === "pick" && perms.canPickProduct ? (
                <Form.Item label={t("产品")} extra={t("同一款下的产品可多选；价格、库存、货源不在这里管理")} required>
                  <Select
                    mode="multiple"
                    showSearch={{ filterOption: false, onSearch: (q: string) => void productSearch(q).then((r) => setFound(r.items ?? [])).catch(() => undefined) }}
                    aria-label={t("产品")}
                    value={picked.map((p) => p.productId!)}
                    options={[...picked, ...found].map((p) => ({ value: p.productId!, label: `${p.title ?? ""}（#${p.productId}）` }))}
                    onChange={(ids: string[]) => setPicked([...picked, ...found].filter((p, i, a) => ids.includes(p.productId!) && a.findIndex((x) => x.productId === p.productId) === i))}
                    placeholder={t("输入关键词搜索产品库")}
                  />
                </Form.Item>
              ) : (
                <Space wrap align="start" size="large">
                  <Form.Item
                    label={t("产品标题（英文）")}
                    name="productTitleEn"
                    rules={[{ required: true, whitespace: true, max: LIMITS.productTitle, message: t("必填，不超过 {{max}} 个字符", { max: LIMITS.productTitle }) }]}
                    extra={t("只建产品库里的款与产品，不建零售商品，买家站不会出现")}
                  >
                    <Input style={{ width: 320 }} />
                  </Form.Item>
                  <Form.Item
                    label={t("产品库类目")}
                    name="backendCategoryId"
                    rules={[{ required: true, message: t("请选择产品库类目") }]}
                    extra={boundIds.length === 0 && categoryId ? t("所选展示类目还没有绑定产品库叶子类目，先到展示类目里绑定") : t("来自所选展示类目绑定的叶子类目")}
                  >
                    <Select style={{ minWidth: 240 }} options={boundIds.map((b) => ({ value: b, label: names[b] ? `${names[b]}（#${b}）` : `#${b}` }))} />
                  </Form.Item>
                </Space>
              )}
            </>
          ) : (
            <Typography.Paragraph type="secondary">
              {t("产品库款 #{{family}}，产品 {{products}}", { family: cur?.familyId ?? "", products: (cur?.productIds ?? []).map((p) => `#${p}`).join("、") })}
            </Typography.Paragraph>
          )}

          <Section>{t("标题与描述")}</Section>
          {perms.canListing && (
            <Space wrap style={{ marginBottom: 12 }}>
              <Button loading={translating} disabled={busy || translating} onClick={() => void translate("zh", "en")}>
                {t("AI 翻译草稿：中文 → 英文")}
              </Button>
              <Button loading={translating} disabled={busy || translating} onClick={() => void translate("en", "zh")}>
                {t("AI 翻译草稿：英文 → 中文")}
              </Button>
              <Typography.Text type="secondary">{t("只填目标语言空着的字段；译文需要人工确认，保存前不会生效")}</Typography.Text>
            </Space>
          )}
          {checks.numbers.length > 0 && (
            <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t("请核对数字：{{fields}}", { fields: checks.numbers.join("、") })} />
          )}
          {checks.languages.length > 0 && (
            <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t("请核对译文语言：{{fields}}（可能没有译成目标语言）", { fields: checks.languages.join("、") })} />
          )}
          {machine.length > 0 && (
            <Alert
              type="warning"
              showIcon
              style={{ marginBottom: 12 }}
              message={t("机器翻译，需人工确认")}
              description={t("以下字段含 AI 翻译的草稿：{{fields}}。请逐项核对后再保存。", { fields: machine.join("、") })}
            />
          )}
          {biField(["content", "title"], t("标题"), LIMITS.title)}
          {biField(["content", "shortText"], t("短描述"), LIMITS.shortText)}
          {biField(["content", "description"], t("描述"), LIMITS.description, { multiline: true, rows: 6 })}
          {biField(["content", "badge"], t("角标"), LIMITS.badge)}
          {linesField(["content", "highlights"], t("卖点"))}
          {linesField(["content", "tags"], t("标签"))}
          {biField(["content", "useCases"], t("适用场景"), LIMITS.useCases, { multiline: true })}

          <Section>{t("规格")}</Section>
          <Form.List name={["content", "specs"]}>
            {(fields, { add, remove }) => (
              <Space orientation="vertical" style={{ width: "100%" }}>
                {fields.map((f, i) => (
                  <div key={f.key} style={{ border: "1px solid var(--ant-color-border, #d9d9d9)", borderRadius: 6, padding: 12 }}>
                    <Form.Item label={t("规格 {{n}} 名称", { n: i + 1 })} name={[f.name, "name"]} rules={[biMax(LIMITS.specText), { validator: (_, v) => (v?.en && v?.zh ? Promise.resolve() : Promise.reject(new Error(t("名称需要中英文都填")))) }]}>
                      <BilingualInput label={t("规格 {{n}} 名称", { n: i + 1 })} />
                    </Form.Item>
                    <Form.Item label={t("规格 {{n}} 值", { n: i + 1 })} name={[f.name, "value"]} rules={[biMax(LIMITS.specText), { validator: (_, v) => (v?.en && v?.zh ? Promise.resolve() : Promise.reject(new Error(t("值需要中英文都填")))) }]}>
                      <BilingualInput label={t("规格 {{n}} 值", { n: i + 1 })} />
                    </Form.Item>
                    <Button size="small" danger onClick={() => { remove(f.name); setDirty(true); }}>
                      {t("删除规格 {{n}}", { n: i + 1 })}
                    </Button>
                  </div>
                ))}
                <Button disabled={fields.length >= LIMITS.specs} onClick={() => { add({ name: bi(), value: bi() }); setDirty(true); }}>
                  {t("添加规格")}
                </Button>
              </Space>
            )}
          </Form.List>

          <Section>{t("定制与包装")}</Section>
          {biField(["content", "customization"], t("定制服务"), LIMITS.customization, { multiline: true, help: ON_SITE_IF_FILLED() })}
          {linesField(["content", "customOptions"], t("可定制项"))}
          {linesField(["content", "packaging"], t("包装"))}

          <Section>{t("交易信息")}</Section>
          <Form.Item label={t("起订量（数字，可空）")} name={["content", "moqQty"]} extra={ON_SITE_IF_FILLED()}>
            <InputNumber min={1} precision={0} />
          </Form.Item>
          {biField(["content", "moq"], t("起订量说明"), LIMITS.line, { help: t("留空时站点显示“按询盘确认”") })}
          {biField(["content", "sample"], t("样品"), LIMITS.line)}
          {biField(["content", "leadTime"], t("交期"), LIMITS.line)}
          {biField(["content", "documents"], t("证书与文件"), LIMITS.documents, { multiline: true })}
          <Typography.Paragraph type="secondary">{t("起订量说明、样品、交期、证书与文件都留空时站点只显示起订量一行；填了任何一项，留空的显示“按询盘确认”")}</Typography.Paragraph>

          <Section>{t("成分")}</Section>
          {biField(["content", "ingredients"], t("成分表"), LIMITS.ingredients, { multiline: true, rows: 4, help: t("站点商品页折叠显示；中英文要么都填要么都空") })}

          <Section>{t("可选款式")}</Section>
          <Form.List name={["content", "variants"]}>
            {(fields, { remove, move }) => (
              <Space orientation="vertical" style={{ width: "100%" }}>
                <Typography.Text type="secondary">
                  {fields.length === 0
                    ? t("没有可选款式；规格表导入会按颜色 / 香型 / 规格生成，每款对应一个关联产品")
                    : t("站点商品页显示为“可选款式”；条码与款式图由导入写入，这里可改名称、排序或删除")}
                </Typography.Text>
                {fields.map((f, i) => {
                  const v = form.getFieldValue(["content", "variants", f.name]) as { productId?: string; code?: string; imageKey?: string } | undefined;
                  return (
                    <div key={f.key} style={{ border: "1px solid var(--ant-color-border, #d9d9d9)", borderRadius: 6, padding: 12 }}>
                      <Space align="center" style={{ marginBottom: 8 }} wrap>
                        <Typography.Text strong>{t("款式 {{n}}", { n: i + 1 })}</Typography.Text>
                        {v?.imageKey ? <Thumb url={cur?.contentImageUrls?.[v.imageKey]} alt={t("款式 {{n}}", { n: i + 1 })} size={48} /> : null}
                        <Typography.Text type="secondary">{t("产品 #{{id}}", { id: v?.productId ?? "" })}</Typography.Text>
                        {v?.code ? <Typography.Text type="secondary">{t("条码 {{code}}", { code: v.code })}</Typography.Text> : null}
                      </Space>
                      <Form.Item name={[f.name, "productId"]} hidden>
                        <Input />
                      </Form.Item>
                      <Form.Item name={[f.name, "code"]} hidden>
                        <Input />
                      </Form.Item>
                      <Form.Item name={[f.name, "imageKey"]} hidden>
                        <Input />
                      </Form.Item>
                      <Form.Item
                        label={t("款式 {{n}} 名称", { n: i + 1 })}
                        name={[f.name, "name"]}
                        rules={[biMax(LIMITS.line), { validator: (_, x) => (x?.en && x?.zh ? Promise.resolve() : Promise.reject(new Error(t("名称需要中英文都填")))) }]}
                      >
                        <BilingualInput label={t("款式 {{n}} 名称", { n: i + 1 })} />
                      </Form.Item>
                      <Space>
                        <Button size="small" disabled={i === 0} onClick={() => { move(i, i - 1); setDirty(true); }}>
                          {t("上移款式 {{n}}", { n: i + 1 })}
                        </Button>
                        <Button size="small" disabled={i === fields.length - 1} onClick={() => { move(i, i + 1); setDirty(true); }}>
                          {t("下移款式 {{n}}", { n: i + 1 })}
                        </Button>
                        <Button size="small" danger onClick={() => { remove(f.name); setDirty(true); }}>
                          {t("删除款式 {{n}}", { n: i + 1 })}
                        </Button>
                      </Space>
                    </div>
                  );
                })}
              </Space>
            )}
          </Form.List>

          <Section>{t("详情长图")}</Section>
          <Form.List name={["content", "detailImages"]}>
            {(fields, { add, remove, move }) => (
              <Space orientation="vertical" style={{ width: "100%" }}>
                <Typography.Text type="secondary">{t("站点商品页底部按顺序纵向展示，最多 {{n}} 张", { n: LIMITS.detailImages })}</Typography.Text>
                {fields.map((f, i) => {
                  const key = form.getFieldValue(["content", "detailImages", f.name, "objectKey"]) as string | undefined;
                  return (
                    <div key={f.key} style={{ border: "1px solid var(--ant-color-border, #d9d9d9)", borderRadius: 6, padding: 12 }}>
                      <Space align="center" style={{ marginBottom: 8 }}>
                        <Typography.Text strong>{t("详情图 {{n}}", { n: i + 1 })}</Typography.Text>
                        <Thumb url={key ? (previews[key] ?? cur?.contentImageUrls?.[key]) : undefined} alt={t("详情图 {{n}}", { n: i + 1 })} size={64} />
                        <code>{key}</code>
                      </Space>
                      <Form.Item name={[f.name, "objectKey"]} hidden>
                        <Input />
                      </Form.Item>
                      <Form.Item label={t("详情图 {{n}} 替代文本", { n: i + 1 })} name={[f.name, "alt"]} rules={[biMax(LIMITS.alt)]}>
                        <BilingualInput label={t("详情图 {{n}} 替代文本", { n: i + 1 })} />
                      </Form.Item>
                      <Space>
                        <Button size="small" disabled={i === 0} onClick={() => { move(i, i - 1); setDirty(true); }}>
                          {t("上移详情图 {{n}}", { n: i + 1 })}
                        </Button>
                        <Button size="small" disabled={i === fields.length - 1} onClick={() => { move(i, i + 1); setDirty(true); }}>
                          {t("下移详情图 {{n}}", { n: i + 1 })}
                        </Button>
                        <Button size="small" danger onClick={() => { remove(f.name); setDirty(true); }}>
                          {t("删除详情图 {{n}}", { n: i + 1 })}
                        </Button>
                      </Space>
                    </div>
                  );
                })}
                <UploadButton
                  label={t("上传详情图")}
                  testId="b2b-detail-image-file"
                  disabled={fields.length >= LIMITS.detailImages}
                  onUploaded={(tk) => {
                    add({ objectKey: tk.objectKey, alt: bi() });
                    if (tk.objectKey && tk.publicUrl) setPreviews((p) => ({ ...p, [tk.objectKey!]: tk.publicUrl! }));
                    setDirty(true);
                  }}
                />
              </Space>
            )}
          </Form.List>

          {!isNew && perms.canCost && id && <TradePanel listingId={id} />}

          <Section>{t("展示图")}</Section>
          <Form.List name="media">
            {(fields, { add, remove, move }) => (
              <Space orientation="vertical" style={{ width: "100%" }}>
                <Typography.Text type="secondary">{t("第一张是首图；发布至少需要 1 张，最多 {{n}} 张，jpg、png 或 webp", { n: LIMITS.media })}</Typography.Text>
                {fields.map((f, i) => {
                  const key = form.getFieldValue(["media", f.name, "objectKey"]) as string | undefined;
                  return (
                    <div key={f.key} style={{ border: "1px solid var(--ant-color-border, #d9d9d9)", borderRadius: 6, padding: 12 }}>
                      <Space align="center" style={{ marginBottom: 8 }}>
                        <Typography.Text strong>{t("展示图 {{n}}", { n: i + 1 })}</Typography.Text>
                        <Thumb
                          url={key ? (previews[key] ?? cur?.media?.find((m) => m.objectKey === key)?.url) : undefined}
                          alt={altOf(form.getFieldValue(["media", f.name, "alt"])) || t("展示图 {{n}}", { n: i + 1 })}
                          size={64}
                        />
                        <code>{key}</code>
                      </Space>
                      <Form.Item name={[f.name, "objectKey"]} hidden>
                        <Input />
                      </Form.Item>
                      <Form.Item label={t("展示图 {{n}} 替代文本", { n: i + 1 })} name={[f.name, "alt"]} rules={[biMax(LIMITS.alt)]}>
                        <BilingualInput label={t("展示图 {{n}} 替代文本", { n: i + 1 })} />
                      </Form.Item>
                      <Space>
                        <Button size="small" disabled={i === 0} onClick={() => { move(i, i - 1); setDirty(true); }}>
                          {t("上移展示图 {{n}}", { n: i + 1 })}
                        </Button>
                        <Button size="small" disabled={i === fields.length - 1} onClick={() => { move(i, i + 1); setDirty(true); }}>
                          {t("下移展示图 {{n}}", { n: i + 1 })}
                        </Button>
                        <Button size="small" danger onClick={() => { remove(f.name); setDirty(true); }}>
                          {t("删除展示图 {{n}}", { n: i + 1 })}
                        </Button>
                      </Space>
                    </div>
                  );
                })}
                <UploadButton
                  label={t("上传展示图")}
                  disabled={fields.length >= LIMITS.media}
                  onUploaded={(tk) => {
                    add({ objectKey: tk.objectKey, alt: bi() });
                    if (tk.objectKey && tk.publicUrl) setPreviews((p) => ({ ...p, [tk.objectKey!]: tk.publicUrl! }));
                    setDirty(true);
                  }}
                />
              </Space>
            )}
          </Form.List>
        </Form>
      )}
      <Modal
        title={t("要覆盖已有文字吗？")}
        open={!!overwrite}
        okText={t("覆盖已有文字")}
        cancelText={t("保留已有文字")}
        onOk={() => {
          if (overwrite) applyPatches(overwrite.patches, overwrite.snapshot, overwrite.from);
          setOverwrite(undefined);
        }}
        onCancel={() => setOverwrite(undefined)}
        destroyOnHidden
      >
        <Typography.Paragraph>{t("这些字段的目标语言已经有文字，译文与它不同：{{fields}}", { fields: (overwrite?.patches ?? []).map((p) => p.label).join("、") })}</Typography.Paragraph>
        <Typography.Text type="secondary">{t("覆盖后仍是草稿，保存前可以再改。")}</Typography.Text>
      </Modal>
      <Modal
        title={t("下架展示商品")}
        open={unpublishing}
        okText={t("确认下架")}
        okButtonProps={{ danger: true, disabled: !reason.trim(), loading: busy }}
        cancelText={t("取消")}
        onOk={unpublish}
        onCancel={() => setUnpublishing(false)}
        destroyOnHidden
      >
        <Typography.Paragraph>{t("下架后站点在下一次发布时撤下这个商品页。")}</Typography.Paragraph>
        <Input aria-label={t("下架原因")} maxLength={LIMITS.unpublishReason} showCount value={reason} onChange={(e) => setReason(e.target.value)} placeholder={t("下架原因（必填）")} />
      </Modal>
    </Drawer>
  );
}
