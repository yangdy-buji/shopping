import { Card, Tabs } from "antd";
import { LibraryTab } from "./LibraryTab";
import { t } from "../../i18n";
import { OffersTab } from "./OffersTab";
import { TermsTab } from "./OfferTermsTab";

export { OFFER_STATUS, REVIEW_STATUS } from "./offerShared";

/** 商品管理（管理后台 #28 商品列表、#29 商品编辑、#18 产品库）：价格在“价格管理”页编辑。 */
export function OffersPage() {
  return (
    <Card title={t("商品管理")}>
      <Tabs
        items={[
          { key: "offers", label: t("商品"), children: <OffersTab /> },
          { key: "library", label: t("产品库"), children: <LibraryTab /> },
          { key: "terms", label: t("保修与品牌授权"), children: <TermsTab /> },
        ]}
      />
    </Card>
  );
}
