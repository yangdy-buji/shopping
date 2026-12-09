import { useQuery } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, Card, Col, Descriptions, Drawer, Input, Row, Select, Space, Statistic, Table, Tag, Timeline, Typography } from "antd";
import { useState } from "react";
import { codeText, label } from "../../dict";
import { FeatureOffNotice } from "../../featureFlags";
import { t } from "../../i18n";
import { EXCEPTION_STATUS, EXCEPTION_TYPE, PO_STATUS, type PoSummary, money, supplyApi, time } from "./supplyApi";

const BOARD = ["PENDING", "SUBMITTING", "AWAITING_PAYMENT", "AWAITING_FUNDS", "NEEDS_ACTION", "ACCEPTED", "IN_FULFILLMENT", "SHIPPED"];

/** 采购单详情：状态流水（对供应商的每次调用）、续传阶段名、行、发货、关联工单；收件人只显示掩码。 */
function Detail({ poNo, onClose }: { poNo: string; onClose: () => void }) {
  const q = useQuery({ meta: { silentError: true }, queryKey: ["supply-po", poNo], queryFn: () => supplyApi.purchaseOrder(poNo) });
  const d = q.data;
  const s = d?.summary;
  return (
    <Drawer open width={760} title={`${t("采购单")} ${poNo}`} onClose={onClose}>
      {q.error && <Alert type="error" showIcon message={errorMessage(q.error, t("加载失败"))} />}
      {d && s && (
        <Space direction="vertical" size="middle" style={{ width: "100%" }}>
          <Descriptions size="small" column={2} bordered>
            <Descriptions.Item label={t("状态")}>{label(PO_STATUS, s.status)}</Descriptions.Item>
            <Descriptions.Item label={t("续传阶段")}>{s.stage ?? "-"}</Descriptions.Item>
            <Descriptions.Item label={t("订单号")}>{s.orderNo}</Descriptions.Item>
            <Descriptions.Item label={t("发货单号")}>{s.deliveryNo}</Descriptions.Item>
            <Descriptions.Item label={t("供应商")}>{s.supplierName}</Descriptions.Item>
            <Descriptions.Item label={t("连接")}>{s.connectionId}</Descriptions.Item>
            <Descriptions.Item label={t("供应商订单号")}>{d.extOrderId ?? "-"}</Descriptions.Item>
            <Descriptions.Item label={t("收件人")}>{s.shipToMasked}</Descriptions.Item>
            <Descriptions.Item label={t("预期成本")}>{money(s.expectedTotal)}</Descriptions.Item>
            <Descriptions.Item label={t("实付")}>{money(s.actualTotal)}</Descriptions.Item>
            <Descriptions.Item label={t("第几次路由")}>{d.routeSeq}</Descriptions.Item>
            <Descriptions.Item label={t("提交次数")}>{d.attempt}</Descriptions.Item>
            <Descriptions.Item label={t("最晚发货")}>{time(s.promisedShipBy)}</Descriptions.Item>
            <Descriptions.Item label={t("下次处理")}>{time(d.nextAttemptAt)}</Descriptions.Item>
            {s.lastError && <Descriptions.Item label={t("最近错误")}>{s.lastError}</Descriptions.Item>}
            {s.rejectCode && <Descriptions.Item label={t("拒单原因")}>{s.rejectCode}</Descriptions.Item>}
          </Descriptions>
          <Table
            size="small"
            rowKey="itemId"
            pagination={false}
            dataSource={d.lines ?? []}
            columns={[
              { title: t("订单行"), dataIndex: "itemId" },
              { title: "offerId", dataIndex: "offerId" },
              { title: t("货源变体"), dataIndex: "extVariantId", render: (v: string) => <code>{v}</code> },
              { title: t("平台件数"), dataIndex: "orderQty" },
              { title: t("货源件数"), dataIndex: "sourceQty" },
              { title: t("预期单价"), dataIndex: "expectedUnitCost", render: money },
              { title: t("实付单价"), dataIndex: "actualUnitCost", render: money },
            ]}
          />
          <Card size="small" title={t("发货")}>
            {(d.shipments ?? []).length === 0
              ? "-"
              : (d.shipments ?? []).map((x) => (
                  <div key={x.trackingNo}>
                    {x.carrierCode ?? x.carrierName} <code>{x.trackingNo}</code> {x.status} {time(x.shippedAt)}
                  </div>
                ))}
          </Card>
          <Card size="small" title={t("状态流水")}>
            <Timeline
              items={(d.calls ?? []).map((c) => ({
                children: (
                  <span>
                    {time(c.at)} <code>{c.operation}</code> → {c.outcome} <Typography.Text type="secondary">{c.detail}</Typography.Text>
                  </span>
                ),
              }))}
            />
          </Card>
          {(d.exceptions ?? []).length > 0 && (
            <Card size="small" title={t("关联工单")}>
              {(d.exceptions ?? []).map((e) => (
                <div key={e.id}>
                  {codeText(EXCEPTION_TYPE, e.type)} · {label(EXCEPTION_STATUS, e.status)} · {t("SLA 截止")} {time(e.slaDueAt)}
                </div>
              ))}
            </Card>
          )}
        </Space>
      )}
    </Drawer>
  );
}

/**
 * 供应链 / 采购单看板（平台 SPI 计划 S8 步骤 4，只读）：未终态八栏计数（点栏目筛选）、三个积压指标（供应链页「监控告警」）、列表与详情。
 */
export function PurchaseOrderBoardPage() {
  const [status, setStatus] = useState<string>();
  const [supplierId, setSupplierId] = useState<string>();
  const [keyword, setKeyword] = useState("");
  const [detail, setDetail] = useState<string | null>(null);
  const board = useQuery({ meta: { silentError: true }, queryKey: ["supply-board"], queryFn: supplyApi.board });
  const suppliers = useQuery({ queryKey: ["supply-suppliers"], queryFn: supplyApi.suppliers });
  const list = useQuery({ meta: { silentError: true },
    queryKey: ["supply-pos", status, supplierId, keyword],
    queryFn: () => supplyApi.purchaseOrders({ status, supplierId, keyword: keyword || undefined }),
  });
  const b = board.data;
  return (
    <Space direction="vertical" size="middle" style={{ width: "100%" }}>
      <FeatureOffNotice
        items={[
          { flags: ["supply.enabled"], message: t("供应链未开启（开关 supply.enabled），不会生成新的采购单，本页只显示已有数据") },
          { flags: ["supply.po.submit"], message: t("采购单提交未开启（开关 supply.po.submit），新采购单停在待提交，不会发给供应商") },
        ]}
      />
      <Card title={t("采购单看板")} loading={board.isPending}>
        {board.error && <Alert type="error" showIcon message={errorMessage(board.error, t("加载失败"))} />}
        <Row gutter={[12, 12]}>
          {BOARD.map((s) => (
            <Col key={s} xs={12} sm={6} lg={3}>
              <Card
                size="small"
                hoverable
                onClick={() => setStatus(status === s ? undefined : s)}
                style={status === s ? { borderColor: "#1677ff" } : undefined}
              >
                <Statistic title={label(PO_STATUS, s)} value={b?.counts?.[s] ?? 0} />
              </Card>
            </Col>
          ))}
        </Row>
        {b && (
          <Space wrap style={{ marginTop: 12 }}>
            <Tag color={(b.pendingBacklog ?? 0) > 0 ? "red" : "default"}>
              {t("待提交积压（超过 30 分钟）")} {b.pendingBacklog}
            </Tag>
            <Tag color={(b.awaitingPaymentBacklog ?? 0) > 0 ? "red" : "default"}>
              {t("待付款积压（提交超过 2 小时）")} {b.awaitingPaymentBacklog}
            </Tag>
            <Tag color={(b.acceptedNotShipped24h ?? 0) > 0 ? "red" : "default"}>
              {t("付款后 24 小时未发货")} {b.acceptedNotShipped24h}
            </Tag>
          </Space>
        )}
      </Card>
      <Card>
        <Space style={{ marginBottom: 12 }} wrap>
          <Select
            allowClear
            placeholder={t("全部状态")}
            style={{ width: 160 }}
            value={status}
            onChange={setStatus}
            options={Object.entries(PO_STATUS).map(([value, l]) => ({ value, label: l }))}
          />
          <Select
            allowClear
            placeholder={t("全部供应商")}
            style={{ width: 200 }}
            value={supplierId}
            onChange={setSupplierId}
            options={(suppliers.data ?? []).map((s) => ({ value: s.supplierId!, label: s.name }))}
          />
          <Input.Search allowClear placeholder={t("采购单号 / 订单号 / 发货单号")} style={{ width: 280 }} onSearch={(v) => setKeyword(v.trim())} />
        </Space>
        {list.error && <Alert type="error" showIcon message={errorMessage(list.error, t("加载失败"))} />}
        <Table<PoSummary>
          rowKey="poNo"
          size="small"
          loading={list.isPending}
          dataSource={list.data ?? []}
          scroll={{ x: true }}
          onRow={(r) => ({ onClick: () => setDetail(r.poNo!), style: { cursor: "pointer" } })}
          columns={[
            { title: t("采购单号"), dataIndex: "poNo", render: (v: string) => <code>{v}</code> },
            { title: t("订单号"), dataIndex: "orderNo" },
            { title: t("供应商"), dataIndex: "supplierName" },
            { title: t("状态"), dataIndex: "status", render: (v: string) => <Tag>{label(PO_STATUS, v)}</Tag> },
            { title: t("续传阶段"), dataIndex: "stage", render: (v?: string) => v ?? "-" },
            { title: t("收件人"), dataIndex: "shipToMasked" },
            { title: t("预期成本"), dataIndex: "expectedTotal", render: money },
            { title: t("实付"), dataIndex: "actualTotal", render: money },
            { title: t("最晚发货"), dataIndex: "promisedShipBy", render: time },
            { title: t("创建时间"), dataIndex: "createdAt", render: time },
          ]}
        />
      </Card>
      {detail && <Detail poNo={detail} onClose={() => setDetail(null)} />}
    </Space>
  );
}
