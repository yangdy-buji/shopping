import type { AttributeItem, CategoryItem, TemplateResponse } from "../../api";

/** 商品页面测试共用的接口数据。 */
export const categories: CategoryItem[] = [
  {
    categoryId: "1",
    parentId: "0",
    level: 1,
    name: "Appliances",
    leaf: false,
    status: "ENABLED",
    children: [
      { categoryId: "11", parentId: "1", level: 2, name: "Window AC", leaf: true, status: "ENABLED", children: [] },
      { categoryId: "12", parentId: "1", level: 2, name: "Snacks", leaf: true, status: "DISABLED", restrictedType: "FOOD", children: [] },
    ],
  },
];
export const attributes: AttributeItem[] = [
  { attributeId: "100", code: "color", name: "Color", type: "VARIANT", inputType: "SINGLE", values: [{ valueId: "1001", value: "Black" }, { valueId: "1002", value: "White" }] },
  { attributeId: "200", code: "cooling_btu", name: "Cooling", type: "KEY", inputType: "NUMBER", unit: "BTU", values: [] },
];
export const template: TemplateResponse = {
  categoryId: "11",
  categoryPath: "Appliances > Window AC",
  leaf: true,
  attributes: [{ attributeId: "200", code: "cooling_btu", name: "Cooling", type: "KEY", inputType: "NUMBER", unit: "BTU", required: true, searchable: false, sort: 0, values: [] }],
};
