import { Card, Empty } from "antd";

/** 工作台：迭代 1 起接入待办计数（TodoCountApi 聚合）与经营指标。 */
export function DashboardPage() {
  return (
    <Card title="工作台">
      <Empty description="待办与经营指标将在后续迭代接入" />
    </Card>
  );
}
