import { useQuery } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, Card, Col, Row, Space, Statistic, Table, Tag, Typography } from "antd";
import { label } from "../../dict";
import { FeatureOffNotice } from "../../featureFlags";
import { t } from "../../i18n";
import { HEALTH, SUPPLIER_STATUS, type SupplyHealth, supplyApi, time } from "./supplyApi";

type Conn = NonNullable<SupplyHealth["connections"]>[number];

/**
 * 供应链 / 连接健康（平台 SPI 计划 S8 步骤 7，只读）：每个连接的健康状态与最近错误、提供方声明的推送主题与最近收到时间、本实例近一小时的调用量与失败率
 * （取运行时统计，与「扩展与接入」同源；找不到接入包时显示「未接入」），以及未结工单与积压。
 */
export function HealthPage() {
  const q = useQuery({ meta: { silentError: true }, queryKey: ["supply-health"], queryFn: supplyApi.health });
  const h = q.data;
  return (
    <Space direction="vertical" size="middle" style={{ width: "100%" }}>
      <FeatureOffNotice
        items={[
          { flags: ["supply.enabled"], message: t("供应链未开启（开关 supply.enabled），不接收供应商推送、不做健康检查，本页数据可能不是最新") },
          { flags: ["supply.sync"], message: t("库存与成本同步未开启（开关 supply.sync），供应商推送的库存、成本与下架不会处理") },
        ]}
      />
      <Card title={t("连接健康")} loading={q.isPending}>
        {q.error && <Alert type="error" showIcon message={errorMessage(q.error, t("加载失败"))} />}
        {h && (
          <Row gutter={12}>
            <Col xs={12} md={6}>
              <Statistic title={t("未结工单")} value={h.openExceptions ?? 0} />
            </Col>
            <Col xs={12} md={6}>
              <Statistic title={t("付款后 24 小时未发货")} value={h.acceptedNotShipped24h ?? 0} />
            </Col>
            <Col xs={24} md={12}>
              <Typography.Text type="secondary">
                {t("生成于")} {time(h.generatedAt)}
              </Typography.Text>
            </Col>
          </Row>
        )}
      </Card>
      <Card>
        <Table<Conn>
          size="middle"
          sticky={{ offsetHeader: 56 }}
          scroll={{ x: "max-content", y: "calc(100vh - 314px)" }}
          rowKey={(c) => `${c.supplierId}-${c.connectionId}`}
          loading={q.isPending}
          dataSource={h?.connections ?? []}
          columns={[
            { title: t("供应商"), dataIndex: "supplierCode" },
            { title: t("连接"), dataIndex: "connectionId", render: (v: string) => <code>{v}</code> },
            { title: t("提供方"), dataIndex: "providerCode" },
            { title: t("状态"), dataIndex: "status", render: (v: string) => label(SUPPLIER_STATUS, v) },
            {
              title: t("健康"),
              dataIndex: "healthStatus",
              render: (v: string) => <Tag color={v === "UP" ? "green" : v === "UNKNOWN" ? "default" : "red"}>{label(HEALTH, v)}</Tag>,
            },
            { title: t("最近错误"), key: "err", render: (_: unknown, c) => (c.lastError ? `${c.lastError}（${time(c.lastErrorAt)}）` : "-") },
            {
              title: t("近一小时调用 / 失败率"),
              key: "calls",
              render: (_: unknown, c) =>
                c.callStats ? `${c.callStats.calls} / ${((c.callStats.failureRate ?? 0) * 100).toFixed(1)}%` : <Tag>{t("未接入")}</Tag>,
            },
            {
              title: t("推送主题最近收到"),
              key: "topics",
              render: (_: unknown, c) =>
                (c.declaredTopics ?? []).length === 0
                  ? t("不推送")
                  : (c.declaredTopics ?? []).map((topic) => (
                      <div key={topic}>
                        <code>{topic}</code> {c.topics?.[topic] ? time(c.topics[topic]) : t("未收到")}
                      </div>
                    )),
            },
          ]}
        />
      </Card>
    </Space>
  );
}
