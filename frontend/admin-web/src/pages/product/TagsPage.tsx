import { Card, Tabs } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { useStaffSession } from "../../session";
import { t as tr } from "../../i18n";
import { DefinitionsTab } from "./TagDefinitionsTab";
import { InstancesTab } from "./TagInstancesTab";
import { RulesTab } from "./TagRulesTab";

export { toDefineRequest } from "./tagsShared";

/** 标签与扩展属性（管理后台 #22，专题“模型扩展与打标”）：定义与能力双人复核、实例打标与批量、规则打标。 */
export function TagsPage() {
  const session = useStaffSession();
  const perms = session.data?.permissions ?? [];
  const has = (p: string) => perms.includes(p) || perms.includes("*");
  const [tab, setTab] = useState("defs");
  const [creating, setCreating] = useState(false);
  return (
    <Card
      title={tr("标签与扩展属性")}
      // 主操作放在卡片右上角，只在“定义”页签显示（UX 第二轮）
      extra={
        tab === "defs" && has("ext:definition") ? (
          <Button type="primary" onClick={() => setCreating(true)}>
            {tr("新建定义")}</Button>
        ) : null
      }
    >
      <Tabs
        activeKey={tab}
        onChange={setTab}
        items={[
          { key: "defs", label: tr("定义"), children: <DefinitionsTab creating={creating} setCreating={setCreating} /> },
          ...(has("ext:tag") ? [{ key: "instances", label: tr("打标"), children: <InstancesTab /> }] : []),
          ...(has("ext:definition") ? [{ key: "rules", label: tr("规则打标"), children: <RulesTab /> }] : []),
        ]}
      />
    </Card>
  );
}
