import { Card, Tabs } from "antd";
import { AdjustmentTab } from "./AdjustmentTab";
import { LogTab } from "./LogTab";
import { StockTab } from "./StockTab";

/** 库存调整（管理后台“库存管理”一期单仓）：库存列表与安全库存、调整单（入库 / 调整 / 盘点 / 报损 / 残次处置）、库存流水。 */
export function InventoryPage() {
  return (
    <Card title="库存调整">
      <Tabs
        items={[
          { key: "stocks", label: "库存", children: <StockTab /> },
          { key: "adjustments", label: "调整单", children: <AdjustmentTab /> },
          { key: "logs", label: "流水", children: <LogTab /> },
        ]}
      />
    </Card>
  );
}
