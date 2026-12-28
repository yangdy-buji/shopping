import { useQueries, useQuery } from "@tanstack/react-query";
import { Collapse, Form, Radio, Select, TreeSelect, Typography } from "antd";
import { useState } from "react";
import { catalogApi, offerApi } from "../../api";
import { t as tr } from "../../i18n";
import { leafTreeData } from "../product/CategoriesPage";
import type { PromotionRequest } from "./promotionApi";

/** 适用范围（活动与券模板同一结构）。 */
export type Scope = NonNullable<PromotionRequest["scope"]>;

/** 活动、券模板表单里的范围字段。 */
export type ScopeFormValues = {
  scopeMode?: "ALL" | "LIMITED";
  productIds?: string[];
  categoryIds?: string[];
  tagCodes?: string[];
};

/** 表单不能编辑、但保存时必须原样带回的范围条件。 */
const KEPT = ["brandIds", "offerIds", "excludeProductIds", "excludeOfferIds", "excludeTagCodes"] as const;
const LIMITS = ["productIds", "categoryIds", "tagCodes", ...KEPT] as const;

const nonEmpty = (a?: string[]) => (a && a.length > 0 ? a : undefined);

export function isLimited(scope?: Scope): boolean {
  return LIMITS.some((k) => !!nonEmpty(scope?.[k]));
}

const hasKept = (scope?: Scope) => KEPT.some((k) => !!nonEmpty(scope?.[k]));

/** 已有范围 → 表单初值。 */
export function scopeFormValues(scope?: Scope): ScopeFormValues {
  return {
    scopeMode: isLimited(scope) ? "LIMITED" : "ALL",
    productIds: scope?.productIds,
    categoryIds: scope?.categoryIds,
    tagCodes: scope?.tagCodes,
  };
}

/**
 * 表单 → 接口的适用范围。接口按整份覆盖、不传即全场通用，所以品牌、规格、排除等表单里不能改的条件要从原范围带回；
 * 只有明确选了“全场通用”才清空。
 */
export function toScope(v: ScopeFormValues, initial?: Scope): Scope | undefined {
  const services = initial?.includeServices ? { includeServices: true } : undefined;
  if (v.scopeMode === "ALL") return services;
  const scope: Scope = { productIds: nonEmpty(v.productIds), categoryIds: nonEmpty(v.categoryIds), tagCodes: nonEmpty(v.tagCodes), ...services };
  for (const k of KEPT) {
    const kept = nonEmpty(initial?.[k]);
    if (kept) scope[k] = kept;
  }
  return isLimited(scope) ? scope : services;
}

/** 列表里的适用范围说明。 */
export function describeScope(scope?: Scope): string {
  if (!isLimited(scope)) return tr("全场通用");
  const n = (k: (typeof LIMITS)[number]) => scope?.[k]?.length ?? 0;
  const parts = [
    n("productIds") && tr("{{n}} 个商品", { n: n("productIds") }),
    n("categoryIds") && tr("{{n}} 个类目", { n: n("categoryIds") }),
    n("tagCodes") && tr("{{n}} 个标签", { n: n("tagCodes") }),
    n("brandIds") && tr("{{n}} 个品牌", { n: n("brandIds") }),
    n("offerIds") && tr("{{n}} 个规格", { n: n("offerIds") }),
  ].filter(Boolean);
  const excluded = n("excludeProductIds") + n("excludeOfferIds") + n("excludeTagCodes") > 0;
  if (parts.length === 0) return tr("全场通用（部分商品除外）");
  return parts.join(tr("、")) + (excluded ? tr("（部分商品除外）") : "");
}

/** 按商品标题 / SKU 搜索后选择，值是产品 id（同一产品的各规格一起参加）。已选的按产品 id 查出标题，查不到的显示 id。 */
export function ProductScopeSelect({ value, onChange }: { value?: string[]; onChange?: (v: string[]) => void }) {
  const [keyword, setKeyword] = useState<string>();
  const found = useQuery({
    queryKey: ["promo-scope-products", keyword],
    queryFn: () => offerApi.list({ keyword, page: 1 }),
    enabled: !!keyword,
    meta: { silentError: true },
  });
  const selected = useQueries({
    queries: (value ?? []).map((productId) => ({
      queryKey: ["promo-scope-product", productId],
      queryFn: () => offerApi.list({ productId, page: 1 }),
      staleTime: 5 * 60_000,
      meta: { silentError: true },
    })),
  });
  const options = new Map<string, string>();
  for (const o of [...(found.data?.items ?? []), ...selected.flatMap((q) => q.data?.items ?? [])]) {
    if (o.productId && !options.has(o.productId)) options.set(o.productId, o.title ?? o.productId);
  }
  for (const id of value ?? []) if (!options.has(id)) options.set(id, tr("产品 {{id}}", { id }));
  return (
    <Select
      mode="multiple"
      aria-label={tr("圈选商品")}
      showSearch
      filterOption={false}
      onSearch={(v) => setKeyword(v.trim() || undefined)}
      loading={found.isFetching}
      placeholder={tr("输入标题或 SKU 搜索")}
      value={value}
      onChange={onChange}
      options={[...options].map(([id, title]) => ({ value: id, label: title }))}
    />
  );
}

function CategoryScopeSelect({ value, onChange }: { value?: string[]; onChange?: (v: string[]) => void }) {
  const cats = useQuery({ queryKey: ["categories"], queryFn: catalogApi.categories, meta: { silentError: true } });
  return (
    <TreeSelect
      multiple
      aria-label={tr("圈选类目")}
      treeData={leafTreeData(cats.data)}
      showSearch
      treeNodeFilterProp="title"
      placeholder={tr("选择类目（末级）")}
      value={value}
      onChange={onChange}
    />
  );
}

/** 适用范围表单项（活动与券模板共用），放在 Form 里；initial 为编辑前的范围。 */
export function ScopeFields({ initial }: { initial?: Scope }) {
  const form = Form.useFormInstance<ScopeFormValues>();
  const mode = Form.useWatch("scopeMode", form) ?? scopeFormValues(initial).scopeMode;
  const kept = hasKept(initial);
  return (
    <>
      <Form.Item
        name="scopeMode"
        label={tr("适用范围")}
        dependencies={["productIds", "categoryIds", "tagCodes"]}
        rules={[
          {
            validator: (_, v) =>
              v === "LIMITED" && !isLimited(toScope(form.getFieldsValue(true), initial))
                ? Promise.reject(new Error(tr("请至少选择一个商品、类目或标签")))
                : Promise.resolve(),
          },
        ]}
      >
        <Radio.Group
          options={[
            { value: "ALL", label: tr("全场通用") },
            { value: "LIMITED", label: tr("指定商品或类目") },
          ]}
        />
      </Form.Item>
      {mode === "LIMITED" && (
        <>
          {kept && (
            <Typography.Paragraph type="secondary">
              {tr("原有范围：{{scope}}。其中品牌、规格与排除商品不能在这里修改，保存时保持不变。", { scope: describeScope(initial) })}
            </Typography.Paragraph>
          )}
          <Form.Item name="productIds" label={tr("适用商品")}>
            <ProductScopeSelect />
          </Form.Item>
          <Form.Item name="categoryIds" label={tr("适用类目")}>
            <CategoryScopeSelect />
          </Form.Item>
          <Collapse
            ghost
            size="small"
            items={[
              {
                key: "tags",
                label: tr("高级：按标签圈品"),
                forceRender: true,
                children: (
                  <Form.Item name="tagCodes" label={tr("适用标签（填写标签编码）")}>
                    <Select aria-label={tr("圈品标签")} mode="tags" tokenSeparators={[","]} placeholder="plat.oversize" />
                  </Form.Item>
                ),
              },
            ]}
          />
        </>
      )}
    </>
  );
}
