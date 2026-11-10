import { useQuery } from "@tanstack/react-query";
import { Divider, Form, Input, InputNumber, Select } from "antd";
import { catalogApi, type AttributeItem, type TemplateResponse } from "../../api";
import { ImageInput } from "./ImageInput";
import { t as tr } from "../../i18n";

/** 表单值：variant 与 attr 以属性 id 为键，提交时转为接口结构。 */
export interface ProductFormValues {
  title: string;
  gtin?: string;
  modelNumber?: string;
  weightLb?: number;
  mainImage?: string;
  bulletPoints?: string[];
  detailHtml?: string;
  variant?: Record<string, string>;
  attr?: Record<string, string | string[] | number>;
}

type Template = TemplateResponse["attributes"];

/** 表单值 → 接口的 variantAttrs / attrs。 */
export function toProductPayload(v: ProductFormValues, template: Template = [], variantAttrIds: string[] = []) {
  const variantAttrs = variantAttrIds.filter((id) => v.variant?.[id]).map((id) => ({ attrId: id, valueId: v.variant![id] }));
  const attrs = (template ?? [])
    .filter((t) => t.type !== "VARIANT" && v.attr?.[t.attributeId!] !== undefined && v.attr?.[t.attributeId!] !== "")
    .map((t) => {
      const raw = v.attr![t.attributeId!];
      if (t.inputType === "NUMBER") return { attrId: t.attributeId!, number: Number(raw) };
      if (t.inputType === "TEXT") return { attrId: t.attributeId!, text: String(raw) };
      return { attrId: t.attributeId!, valueIds: Array.isArray(raw) ? raw.map(String) : [String(raw)] };
    });
  return {
    title: v.title,
    gtin: v.gtin || undefined,
    modelNumber: v.modelNumber || undefined,
    weightLb: v.weightLb,
    mainImage: v.mainImage,
    bulletPoints: v.bulletPoints,
    detailHtml: v.detailHtml,
    variantAttrs,
    attrs,
  };
}

/** 产品字段（运营建品与商家提交新产品共用）：按类目模板渲染规格属性，按款的变体维度渲染变体取值。 */
export function ProductFields({ categoryId, variantAttrIds = [] }: { categoryId?: string; variantAttrIds?: string[] }) {
  const template = useQuery({ queryKey: ["catalog-template", categoryId], queryFn: () => catalogApi.template(categoryId!), enabled: !!categoryId });
  const attributes = useQuery({ queryKey: ["catalog-attributes"], queryFn: catalogApi.attributes });
  const byId = new Map<string, AttributeItem>((attributes.data ?? []).map((a) => [a.attributeId!, a]));

  return (
    <>
      <Form.Item label={tr("标题")} name="title" rules={[{ required: true }]}>
        <Input />
      </Form.Item>
      <Form.Item label="GTIN / UPC" name="gtin">
        <Input />
      </Form.Item>
      <Form.Item label={tr("制造商型号")} name="modelNumber">
        <Input />
      </Form.Item>
      <Form.Item label={tr("毛重（磅）")} name="weightLb">
        <InputNumber min={0} step={0.1} />
      </Form.Item>
      <Form.Item label={tr("主图")} name="mainImage">
        <ImageInput />
      </Form.Item>
      <Form.Item label={tr("卖点（3–6 条）")} name="bulletPoints">
        <Select mode="tags" aria-label={tr("卖点")} />
      </Form.Item>
      <Form.Item label={tr("图文详情")} name="detailHtml">
        <Input.TextArea rows={3} />
      </Form.Item>
      {variantAttrIds.length > 0 && <Divider plain>{tr("变体")}</Divider>}
      {variantAttrIds.map((id) => (
        <Form.Item key={id} label={byId.get(id)?.name ?? id} name={["variant", id]} rules={[{ required: true }]}>
          <Select aria-label={tr("变体 {{value}}", { value: byId.get(id)?.code ?? id })} options={(byId.get(id)?.values ?? []).map((x) => ({ value: x.valueId!, label: x.value }))} />
        </Form.Item>
      ))}
      {(template.data?.attributes ?? []).some((t) => t.type !== "VARIANT") && <Divider plain>{tr("规格属性")}</Divider>}
      {(template.data?.attributes ?? [])
        .filter((t) => t.type !== "VARIANT")
        .map((t) => (
          <Form.Item key={t.attributeId} label={`${t.name}${t.unit ? `（${t.unit}）` : ""}`} name={["attr", t.attributeId!]} rules={[{ required: !!t.required }]}>
            {t.inputType === "NUMBER" ? (
              <InputNumber aria-label={t.code} />
            ) : t.inputType === "TEXT" ? (
              <Input aria-label={t.code} />
            ) : (
              <Select
                aria-label={t.code}
                mode={t.inputType === "MULTI" ? "multiple" : undefined}
                options={(t.values ?? []).map((x) => ({ value: x.valueId!, label: x.value }))}
              />
            )}
          </Form.Item>
        ))}
    </>
  );
}
