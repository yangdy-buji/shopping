import { useQuery } from "@tanstack/react-query";
import { Alert, Card, Space, Steps, Table, Tabs, Tag, Tooltip, Typography } from "antd";
import { Link } from "react-router";
import { flowApi, type FlowItem, type FlowStageItem } from "./opsApi";
import { t as tr } from "../../i18n";

const ROLE: Record<string, string> = { BUYER: tr("买家"), SELLER: tr("商家"), OPS: tr("运营") };

/** 子单主状态（后端 OrderStatus；一期 stage 即主状态）。 */
const STATUS: Record<string, string> = {
  WAIT_PAY: tr("待支付"),
  WAIT_SHIP: tr("待发货"),
  SHIPPED: tr("已发货"),
  COMPLETED: tr("已完成"),
  CLOSED: tr("已关闭"),
};

/** 订单动作（后端 OrderActionCodes）。 */
const ACTION: Record<string, string> = {
  PAY: tr("支付"),
  CANCEL: tr("取消"),
  CANCEL_AFTER_PAY: tr("付款后取消"),
  MODIFY_ADDRESS: tr("改地址"),
  APPLY_RETURN: tr("申请退货"),
  REPORT_NOT_RECEIVED: tr("反馈未收到"),
  VIEW_LOGISTICS: tr("查看物流"),
  DOWNLOAD_RECEIPT: tr("下载收据"),
  REBUY: tr("再次购买"),
  DELETE: tr("删除订单"),
  VIEW_CODE: tr("查看券码"),
  CONFIRM_SERVICE: tr("确认服务完成"),
  BOOK_SERVICE: tr("预约服务"),
  RESCHEDULE_SERVICE: tr("改约服务"),
  VIEW_SERVICE: tr("查看服务"),
  ADD_REMARK: tr("加备注"),
  INTERCEPT: tr("拦截"),
  FORCE_CLOSE: tr("强制关单"),
  COMPLETE_BY_OPS: tr("代为完成"),
  CONFIRM_RECEIPT: tr("确认收货"),
  POSTPONE_COMPLETION: tr("延后完成"),
  CANCEL_BY_OPS: tr("代取消"),
};

/** 中文名 + 灰色小字原码；未登记的原样显示。 */
function Coded({ code, dict }: { code: string; dict: Record<string, string> }) {
  return dict[code] ? (
    <Tooltip title={code}>
      <span style={{ whiteSpace: "nowrap" }}>{dict[code]}</span>
    </Tooltip>
  ) : (
    <code>{code}</code>
  );
}

/** ISO-8601 时长（PT15M、P7D、P1DT2H）→ “15 分钟”“7 天”“1 天 2 小时”；解析不了的原样返回。 */
export function isoDuration(v?: string): string {
  const m = /^P(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?$/.exec(v ?? "");
  if (!m || !v || v === "P" || v.endsWith("T")) return v ?? "";
  const parts = [
    m[1] && tr("{{n}} 天", { n: Number(m[1]) }),
    m[2] && tr("{{n}} 小时", { n: Number(m[2]) }),
    m[3] && tr("{{n}} 分钟", { n: Number(m[3]) }),
    m[4] && tr("{{n}} 秒", { n: Number(m[4]) }),
  ].filter(Boolean);
  return parts.length ? parts.join(" ") : v;
}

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
          {
            title: tr("阶段"),
            dataIndex: "code",
            width: 110,
            render: (c: string) => (
              <Space direction="vertical" size={0}>
                <span style={{ whiteSpace: "nowrap" }}>{STATUS[c] ?? c}</span>
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  {c}
                </Typography.Text>
              </Space>
            ),
          },
          { title: tr("主状态"), dataIndex: "mainStatus", width: 80, render: (c: string) => <Coded code={c} dict={STATUS} /> },
          { title: tr("买家文案"), dataIndex: "buyerLabel", width: 120 },
          { title: tr("运营文案"), dataIndex: "opsLabel", width: 90, render: (v: string) => <span style={{ whiteSpace: "nowrap" }}>{v}</span> },
          {
            title: tr("可转到"),
            dataIndex: "nextStages",
            width: 130,
            render: (n: string[] = []) =>
              n.length === 0 ? (
                tr("终态")
              ) : (
                <Space size={[4, 0]} wrap split="、">
                  {n.map((x) => (
                    <Coded key={x} code={x} dict={STATUS} />
                  ))}
                </Space>
              ),
          },
          {
            title: tr("各角色动作"),
            dataIndex: "actions",
            render: (a: Record<string, string[]> = {}) =>
              Object.entries(a).map(([role, list]) => (
                <div key={role}>
                  {ROLE[role] ?? role}：
                  {list.map((x) => (
                    <Tooltip key={x} title={x}>
                      <Tag>{ACTION[x] ?? x}</Tag>
                    </Tooltip>
                  ))}
                </div>
              )),
          },
          {
            title: tr("超时与当前参数"),
            dataIndex: "timeouts",
            width: 300,
            render: (t: FlowStageItem["timeouts"] = []) =>
              t.map((x) => (
                <div key={x.configKey}>
                  {x.action}：
                  <Tooltip title={tr("参数 {{key}} = {{value}}", { key: x.configKey, value: x.currentValue })}>
                    <Typography.Text strong style={{ whiteSpace: "nowrap" }}>{isoDuration(x.currentValue)}</Typography.Text>
                  </Tooltip>
                </div>
              )),
          },
          { title: tr("在途"), dataIndex: "orders", width: 70, align: "right", onHeaderCell: () => ({ style: { whiteSpace: "nowrap" } }) },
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
