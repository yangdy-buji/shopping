import { t as tr } from "../../i18n";
/** 调整单类型（与后端 AdjustmentType 一致）。 */
export const ADJUSTMENT_TYPES: { value: string; label: string; hint: string }[] = [
  { value: "INBOUND", label: tr("采购入库"), hint: tr("数量为入库件数，须填采购单价") },
  { value: "ADJUST", label: tr("调整"), hint: tr("数量为增减量，可为负数") },
  { value: "STOCKTAKE", label: tr("盘点"), hint: tr("数量为实盘可售数，可售 = 实盘 − 预占 − 已扣减未出库") },
  { value: "DAMAGE", label: tr("报损"), hint: tr("从可售转入残次") },
  { value: "SCRAP", label: tr("残次销毁"), hint: tr("减少残次") },
  { value: "RTV", label: tr("残次退供应商"), hint: tr("减少残次，可记索赔金额") },
  { value: "LIQUIDATE", label: tr("残次清货"), hint: tr("减少残次，可记回收金额") },
  { value: "HAZMAT_DISPOSAL", label: tr("危险品处置"), hint: tr("减少残次") },
];

/** 只读类型的名称（不在新建调整单的下拉框里）：期初库存经初始化脚本 / 期初接口每仓录入一次（变更 iteration-4 #405）。 */
const READ_ONLY_TYPE_LABELS: Record<string, string> = { OPENING: tr("期初库存") };

export const typeLabel = (v?: string) =>
  ADJUSTMENT_TYPES.find((t) => t.value === v)?.label ?? (v ? READ_ONLY_TYPE_LABELS[v] : undefined) ?? v;
