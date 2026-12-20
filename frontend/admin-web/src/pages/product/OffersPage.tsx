import { Card, Tabs } from "antd";
import { LibraryTab } from "./LibraryTab";
import { t } from "../../i18n";
import { OffersTab } from "./OffersTab";
import { TermsTab } from "./OfferTermsTab";
import { useUrlState } from "../../ui/useUrlState";

export { OFFER_STATUS, REVIEW_STATUS } from "./offerShared";

const URL_DEFAULTS = { tab: "offers" };
const TAB_KEYS = ["offers", "library", "terms"];

/** 商品管理（管理后台 #28 商品列表、#29 商品编辑、#18 产品库）：价格在“价格管理”页编辑。 */
export function OffersPage() {
  // 当前页签在地址栏（外部 review 2026-12-19）；各页签自己的筛选参数见 OffersTab、LibraryTab
  const [q, setQ] = useUrlState(URL_DEFAULTS);
  return (
    <Card title={t("商品管理")}>
      <Tabs
        activeKey={TAB_KEYS.includes(q.tab ?? "") ? q.tab : "offers"}
        onChange={(tab) => setQ({ tab })}
        items={[
          { key: "offers", label: t("商品"), children: <OffersTab /> },
          { key: "library", label: t("产品库"), children: <LibraryTab /> },
          { key: "terms", label: t("保修与品牌授权"), children: <TermsTab /> },
        ]}
      />
    </Card>
  );
}
