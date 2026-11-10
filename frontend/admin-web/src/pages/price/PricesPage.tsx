import { Card, Tabs } from "antd";
import { ApprovalsPanel } from "./ApprovalsPanel";
import { GuardrailsPanel } from "./GuardrailsPanel";
import { MsrpPanel } from "./MsrpPanel";
import { OfferPricePanel } from "./OfferPricePanel";
import { t } from "../../i18n";

/**
 * 价格管理（管理后台 30“价格管理”与 21“价格治理”）：按 offer 查看与修改价格、待审批改价、价格护栏。
 * 所有改价经后端同一套护栏；触发护栏的改价须二次确认或主管审批后才生效。
 */
export function PricesPage() {
  return (
    <Card title={t("价格管理")}>
      <Tabs
        items={[
          { key: "offer", label: t("商品价格"), children: <OfferPricePanel /> },
          { key: "approvals", label: t("待审批"), children: <ApprovalsPanel /> },
          { key: "msrp", label: t("MSRP 核验"), children: <MsrpPanel /> },
          { key: "guardrails", label: t("护栏设置"), children: <GuardrailsPanel /> },
        ]}
      />
    </Card>
  );
}
