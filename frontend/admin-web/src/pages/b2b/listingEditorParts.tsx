import {
  Form,
  type FormInstance,
  Input,
  Space,
  Typography,
} from "antd";
import { Button } from "../../ui/async";
import { type Dispatch, type SetStateAction } from "react";
import { t } from "../../i18n";
import {
  BilingualInput,
  BilingualLines,
  biMax,
  linesMax,
} from "./BilingualInput";
import { UploadButton } from "./ImageUpload";
import { Thumb } from "./Thumb";
import {
  LIMITS,
  bi,
  biList,
  type B2bListing,
  type B2bListingSave,
  type B2bMedia,
} from "./b2bApi";

/** 展示商品编辑器的表单工具与列表分区（从 ListingEditor 拆出，iteration-5 #905）。 */
export const altOf = (a?: { en?: string; zh?: string }) => a?.zh || a?.en || "";
/** 系统自动下架写的原因代码（运营填的原因原样显示）。 */
export const systemReason = (code: string) => (code === "PRODUCT_BLOCKED" ? t("关联产品已封禁，系统自动下架") : code);
export const SLUG = /^[a-z0-9]+(-[a-z0-9]+)*$/;

export type Content = NonNullable<B2bListingSave["content"]>;

export interface FormValues {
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

export const emptyContent = (): FormValues["content"] => ({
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

export function initialValues(l?: B2bListing): FormValues {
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

export const biField = (name: string[], label: string, max: number, extra?: { multiline?: boolean; rows?: number; help?: string }) => (
  <Form.Item label={label} name={name} rules={[biMax(max)]} extra={extra?.help} required={false}>
    <BilingualInput label={label} multiline={extra?.multiline} rows={extra?.rows} />
  </Form.Item>
);
export const linesField = (name: string[], label: string) => (
  <Form.Item label={label} name={name} rules={[linesMax(LIMITS.lineItems, LIMITS.line)]} extra={t("一行一条，每种语言最多 {{n}} 条", { n: LIMITS.lineItems })}>
    <BilingualLines label={label} />
  </Form.Item>
);
/** 定制服务与起订量数字：站点商品页有值才显示（b2b-#41 / #15），标明，免得运营以为空着也会出现。 */
export const ON_SITE_IF_FILLED = () => t("填了就显示在站点商品页，空着不显示");
export const Section = ({ children }: { children: string }) => (
  <Typography.Title level={5} style={{ marginTop: 16 }}>
    {children}
  </Typography.Title>
);

/** 后台叶子类目 id → 名称（有产品库权限才查得到；没有就显示 id）。 */
export function flattenNames(nodes: { categoryId?: string; name?: string; children?: unknown[] }[] | undefined, out: Record<string, string> = {}) {
  for (const n of nodes ?? []) {
    if (n.categoryId) out[n.categoryId] = n.name ?? n.categoryId;
    flattenNames(n.children as typeof nodes, out);
  }
  return out;
}

type SetDirty = (dirty: boolean) => void;

interface ImageListProps {
  form: FormInstance<FormValues>;
  cur?: B2bListing;
  previews: Record<string, string>;
  setPreviews: Dispatch<SetStateAction<Record<string, string>>>;
  setDirty: SetDirty;
}

/** 编辑器“规格”分区（从 ListingEditor 拆出）。 */
export function SpecsList({ setDirty }: { setDirty: SetDirty }) {
  return (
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
  );
}

/** 编辑器“可选款式”分区（从 ListingEditor 拆出）。 */
export function VariantsList({ form, cur, setDirty }: { form: FormInstance<FormValues>; cur?: B2bListing; setDirty: SetDirty }) {
  return (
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
  );
}

/** 编辑器“详情长图”分区（从 ListingEditor 拆出）。 */
export function DetailImagesList({ form, cur, previews, setPreviews, setDirty }: ImageListProps) {
  return (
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
  );
}

/** 编辑器“展示图”分区（从 ListingEditor 拆出）。 */
export function MediaList({ form, cur, previews, setPreviews, setDirty }: ImageListProps) {
  return (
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
  );
}
