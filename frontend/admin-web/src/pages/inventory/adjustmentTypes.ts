/** 调整单类型（与后端 AdjustmentType 一致）。 */
export const ADJUSTMENT_TYPES: { value: string; label: string; hint: string }[] = [
  { value: "INBOUND", label: "采购入库", hint: "数量为入库件数，须填采购单价" },
  { value: "ADJUST", label: "调整", hint: "数量为增减量，可为负数" },
  { value: "STOCKTAKE", label: "盘点", hint: "数量为实盘可售数，可售 = 实盘 − 预占 − 已扣减未出库" },
  { value: "DAMAGE", label: "报损", hint: "从可售转入残次" },
  { value: "SCRAP", label: "残次销毁", hint: "减少残次" },
  { value: "RTV", label: "残次退供应商", hint: "减少残次，可记索赔金额" },
  { value: "LIQUIDATE", label: "残次清货", hint: "减少残次，可记回收金额" },
  { value: "HAZMAT_DISPOSAL", label: "危险品处置", hint: "减少残次" },
];

/** 只读类型的名称（不在新建调整单的下拉框里）：期初库存经初始化脚本 / 期初接口每仓录入一次（变更 iteration-4 #405）。 */
const READ_ONLY_TYPE_LABELS: Record<string, string> = { OPENING: "期初库存" };

export const typeLabel = (v?: string) =>
  ADJUSTMENT_TYPES.find((t) => t.value === v)?.label ?? (v ? READ_ONLY_TYPE_LABELS[v] : undefined) ?? v;
