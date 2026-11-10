import { useQuery } from "@tanstack/react-query";
import { Alert, Card, Space, Steps, Table, Tabs, Tag, Typography } from "antd";
import { Link } from "react-router";
import { flowApi, type FlowItem, type FlowStageItem } from "./opsApi";
import { t as tr } from "../../i18n";

const ROLE: Record<string, string> = { BUYER: tr("买家"), SELLER: tr("商家"), OPS: tr("运营") };

function Flow({ flow }: { flow: FlowItem }) {
  const stages = flow.stages ?? [];
  const happy = stages.filter((s) => s.code !== "CLOSED");
  return (
    <Space direction="vertical" style={{ width: "100%" }} size="middle">
      <Typography.Text type="secondary">
        {tr("流程定义")}{" "}<code>{flow.flowCode}</code> {" "}{tr("版本")}{" "}{flow.flowVersion}{tr("；在途子单")}{" "}{flow.inFlightOrders}；{flow.hasLogistics ? tr("有物流") : tr("无物流")}
      </Typography.Text>
      <Steps
        size="small"
        items={happy.map((s) => ({ title: s.opsLabel, description: tr("在途 {{orders}}", { orders: s.orders }) }))}
      />
      <Table<FlowStageItem>
        rowKey="code"
        size="small"
        pagination={false}
        dataSource={stages}
        columns={[
          { title: tr("阶段"), dataIndex: "code", render: (c: string) => <code>{c}</code> },
          { title: tr("主状态"), dataIndex: "mainStatus" },
          { title: tr("买家文案"), dataIndex: "buyerLabel" },
          { title: tr("运营文案"), dataIndex: "opsLabel" },
          { title: tr("可转到"), dataIndex: "nextStages", render: (n: string[] = []) => n.join("、") || tr("终态") },
          {
            title: tr("各角色动作"),
            dataIndex: "actions",
            render: (a: Record<string, string[]> = {}) =>
              Object.entries(a).map(([role, list]) => (
                <div key={role}>
                  {ROLE[role] ?? role}：{list.map((x) => <Tag key={x}>{x}</Tag>)}
                </div>
              )),
          },
          {
            title: tr("超时与当前参数"),
            dataIndex: "timeouts",
            render: (t: FlowStageItem["timeouts"] = []) =>
              t.map((x) => (
                <div key={x.configKey}>
                  {x.action}：<code>{x.currentValue}</code> <Typography.Text type="secondary">{x.configKey}</Typography.Text>
                </div>
              )),
          },
          { title: tr("在途"), dataIndex: "orders" },
        ]}
      />
    </Space>
  );
}

/** 系统设置 / 交易流程查看（管理后台 #23，变更 iteration-5 #252）：只读；流程变更走代码评审与发布，参数在“参数与功能开关”调整。 */
export function FlowsPage() {
  const q = useQuery({ queryKey: ["system-flows"], queryFn: flowApi.list });
  return (
    <Card title={tr("交易流程查看")} loading={q.isPending}>
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 16 }}
        message={
          <>
            {tr("只读。参数在")}{" "}<Link to="/system/config">{tr("参数与功能开关")}</Link> {" "}{tr("调整；流程本身随代码发布。")}</>
        }
      />
      <Tabs
        items={(q.data ?? []).map((f) => ({
          key: f.orderFlowType!,
          label: f.name,
          children: <Flow flow={f} />,
        }))}
      />
    </Card>
  );
}
