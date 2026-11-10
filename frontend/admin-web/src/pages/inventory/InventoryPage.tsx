import { Card, Tabs } from "antd";
import { AdjustmentTab } from "./AdjustmentTab";
import { LogTab } from "./LogTab";
import { StockTab } from "./StockTab";
import { t } from "../../i18n";

/** 库存调整（管理后台“库存管理”一期单仓）：库存列表与安全库存、调整单（入库 / 调整 / 盘点 / 报损 / 残次处置）、库存流水。 */
export function InventoryPage() {
  return (
    <Card title={t("库存调整")}>
      <Tabs
        items={[
          { key: "stocks", label: t("库存"), children: <StockTab /> },
          { key: "adjustments", label: t("调整单"), children: <AdjustmentTab /> },
          { key: "logs", label: t("流水"), children: <LogTab /> },
        ]}
      />
    </Card>
  );
}
