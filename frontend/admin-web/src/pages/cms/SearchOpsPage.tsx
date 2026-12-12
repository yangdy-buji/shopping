import { Card, Space, Tabs } from "antd";
import { t } from "../../i18n";
import { StatusPanel, ReportTab } from "./SearchOpsStatus";
import { SynonymsTab } from "./SearchOpsSynonymsTab";
import { RulesTab } from "./SearchOpsRulesTab";
import { HotTab, SuggestTab } from "./SearchOpsHotSuggest";

export { dateInput, parseIds, windowIso } from "./searchOpsShared";
export { toRuleRequest } from "./SearchOpsRulesTab";

export function SearchOpsPage() {
  return (
    <Card title={t("搜索运营")}>
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        <StatusPanel />
      <Tabs
        destroyInactiveTabPane
        items={[
          { key: "report", label: t("零结果报表"), children: <ReportTab /> },
          { key: "synonyms", label: t("同义词"), children: <SynonymsTab /> },
          { key: "rules", label: t("搜索词干预"), children: <RulesTab /> },
          { key: "hot", label: t("热搜词"), children: <HotTab /> },
          { key: "suggest", label: t("联想词干预"), children: <SuggestTab /> },
          ]}
        />
      </Space>
    </Card>
  );
}
