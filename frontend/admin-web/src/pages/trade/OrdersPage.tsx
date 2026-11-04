import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useStaffSession } from "../../session";
import { Button, Card, Descriptions, Drawer, Form, Input, List, Select, Space, Table, Tag, Timeline, message } from "antd";
import { useState } from "react";
import { tradeAdminApi, type OrderFilter, type OrderRow } from "../../api";
import { RecognitionCard } from "../settlement/RecognitionCard";
import { DelayNoticesCard } from "./DelayNoticesCard";
import { OrderOpsPanel } from "./OrderOpsPanel";

/** 子单状态（后台文案）。 */
export const ORDER_STATUS: Record<string, { label: string; color: string }> = {
  WAIT_PAY: { label: "待支付", color: "orange" },
  WAIT_SHIP: { label: "待发货", color: "blue" },
  SHIPPED: { label: "已发货", color: "cyan" },
  COMPLETED: { label: "已完成", color: "green" },
  CLOSED: { label: "已关闭", color: "default" },
};

function money(m?: { amount?: string; currency?: string }) {
  return m?.amount ? `$${m.amount}` : "—";
}

/**
 * 订单查询（管理后台 #10）：按订单号、父单号、买家 id、状态筛选；详情含收货人（默认脱敏，持有 user:read 显示明文）、
 * 商品与价格明细、支付方式、时间线与状态日志。迭代 3：运营操作（强制关单、代取消、代改地址、代为完成、延后完成，按 OrderActionPolicy 展示），
 * 持有 settlement:read 时显示该子单的收入确认核对。
 */
export function OrdersPage() {
  const [filter, setFilter] = useState<OrderFilter>({});
  const [page, setPage] = useState(1);
  const [open, setOpen] = useState<string>();
  const orders = useQuery({ queryKey: ["admin-orders", filter, page], queryFn: () => tradeAdminApi.orders(filter, page) });
  return (
    <Card title="订单查询">
      <Form
        layout="inline"
        style={{ marginBottom: 16 }}
        onFinish={(v: OrderFilter) => {
          setPage(1);
          setFilter({ ...v });
        }}
      >
        <Form.Item name="orderNo" label="子单号">
          <Input allowClear aria-label="子单号" />
        </Form.Item>
        <Form.Item name="parentOrderNo" label="父单号">
          <Input allowClear aria-label="父单号" />
        </Form.Item>
        <Form.Item name="userId" label="买家 ID">
          <Input allowClear aria-label="买家 ID" />
        </Form.Item>
        <Form.Item name="status" label="状态">
          <Select
            allowClear
            aria-label="状态"
            style={{ width: 120 }}
            options={Object.entries(ORDER_STATUS).map(([value, s]) => ({ value, label: s.label }))}
          />
        </Form.Item>
        <Space>
          <Button type="primary" htmlType="submit">
            查询
          </Button>
          {/* 导出按当前筛选（已点“查询”的条件），买家掩码、邮编只留前 3 位，最多 10000 行（iteration-4 #336） */}
          <Button href={tradeAdminApi.ordersCsvUrl(filter)}>导出 CSV</Button>
        </Space>
      </Form>
      <Table<OrderRow>
        rowKey="orderNo"
        loading={orders.isPending}
        dataSource={orders.data?.items}
        pagination={{ current: page, pageSize: 20, total: orders.data?.total, onChange: setPage }}
        columns={[
          { title: "子单号", dataIndex: "orderNo", render: (v: string) => <Button type="link" onClick={() => setOpen(v)}>{v}</Button> },
          { title: "父单号", dataIndex: "parentOrderNo" },
          { title: "状态", dataIndex: "status", render: (v: string) => <Tag color={ORDER_STATUS[v]?.color}>{ORDER_STATUS[v]?.label ?? v}</Tag> },
          { title: "买家", dataIndex: "buyerMasked" },
          { title: "件数", dataIndex: "itemCount" },
          { title: "实付", dataIndex: "payAmount", render: money },
          { title: "下单时间", dataIndex: "createdAt", render: (v: string) => (v ? new Date(v).toLocaleString("zh-CN") : "") },
        ]}
      />
      {open && <OrderDrawer orderNo={open} onClose={() => setOpen(undefined)} />}
    </Card>
  );
}

function OrderDrawer({ orderNo, onClose }: { orderNo: string; onClose: () => void }) {
  const detail = useQuery({ queryKey: ["admin-order", orderNo], queryFn: () => tradeAdminApi.order(orderNo) });
  const logs = useQuery({ queryKey: ["admin-order-logs", orderNo], queryFn: () => tradeAdminApi.logs(orderNo) });
  const d = detail.data;
  return (
    <Drawer title={`订单 ${orderNo}`} open onClose={onClose} size="large" destroyOnHidden>
      {d && (
        <Space direction="vertical" style={{ width: "100%" }}>
          <OrderOpsPanel detail={d} />
          {d.subText && <Tag>{d.subText}</Tag>}
          <Descriptions column={2} size="small" bordered>
            <Descriptions.Item label="状态">
              <Tag color={ORDER_STATUS[d.status ?? ""]?.color}>{d.statusText}</Tag>
            </Descriptions.Item>
            <Descriptions.Item label="父单号">{d.parentOrderNo}</Descriptions.Item>
            <Descriptions.Item label="收货人">{d.receiver ? `${d.receiver.name} ${d.receiver.phone ?? ""}` : "—"}</Descriptions.Item>
            <Descriptions.Item label="地址">{d.receiver ? `${d.receiver.address} ${d.receiver.state} ${d.receiver.zip}` : "—"}</Descriptions.Item>
            <Descriptions.Item label="支付方式">{d.paymentMethodBrief ?? "—"}</Descriptions.Item>
            <Descriptions.Item label="付款截止">{d.payDeadline ? new Date(d.payDeadline).toLocaleString("zh-CN") : "—"}</Descriptions.Item>
            {d.closeReason && <Descriptions.Item label="关闭原因">{d.closeReason}</Descriptions.Item>}
          </Descriptions>
          <Table
            rowKey="itemId"
            size="small"
            pagination={false}
            dataSource={d.lines}
            columns={[
              { title: "商品", dataIndex: "title" },
              { title: "规格", dataIndex: "saleAttrs", render: (v: string[]) => (v ?? []).join(" / ") },
              { title: "类型", dataIndex: "itemType" },
              { title: "单价", dataIndex: "unitPrice", render: money },
              { title: "数量", dataIndex: "quantity" },
              { title: "实付", dataIndex: "payAmount", render: money },
            ]}
          />
          {d.price && (
            <Descriptions column={3} size="small" title="金额">
              <Descriptions.Item label="商品">{money(d.price.itemAmount)}</Descriptions.Item>
              <Descriptions.Item label="运费">{money(d.price.freight)}</Descriptions.Item>
              <Descriptions.Item label="税">{money(d.price.tax)}</Descriptions.Item>
              <Descriptions.Item label="州规定费用">{money(d.price.regulatoryFee)}</Descriptions.Item>
              <Descriptions.Item label="优惠">{money(d.price.orderPromo)}</Descriptions.Item>
              <Descriptions.Item label="实付">{money(d.price.payAmount)}</Descriptions.Item>
            </Descriptions>
          )}
          {(d.timeline ?? []).length > 0 && (
            <Descriptions column={3} size="small" title="时间线">
              {(d.timeline ?? []).map((t) => (
                <Descriptions.Item key={t.label} label={t.label}>
                  {t.at ? new Date(t.at).toLocaleString("zh-CN") : ""}
                </Descriptions.Item>
              ))}
            </Descriptions>
          )}
          <DelayNoticesCard orderNo={orderNo} />
          <RemarksCard orderNo={orderNo} />
          <RecognitionCard orderNo={orderNo} />
          <Card size="small" title="状态日志">
            <Timeline
              items={(logs.data ?? []).map((l) => ({
                children: `${l.at ? new Date(l.at).toLocaleString("zh-CN") : ""} ${l.event} ${l.from ?? ""} → ${l.to ?? ""}（${l.operatorType}）`,
              }))}
            />
          </Card>
        </Space>
      )}
    </Drawer>
  );
}

/** 内部备注（仅商家与平台可见，只追加；写入需 trade:order:operate，失败按后端原因提示）。 */
export function RemarksCard({ orderNo }: { orderNo: string }) {
  const client = useQueryClient();
  const staff = useStaffSession();
  const staffPerms = new Set(staff.data?.permissions ?? []);
  const canRemark = staffPerms.has("*") || staffPerms.has("trade:order:operate");
  const [text, setText] = useState("");
  const remarks = useQuery({ queryKey: ["admin-order-remarks", orderNo], queryFn: () => tradeAdminApi.remarks(orderNo) });
  const add = useMutation({
    mutationFn: () => tradeAdminApi.addRemark(orderNo, text),
    onSuccess: () => {
      setText("");
      void client.invalidateQueries({ queryKey: ["admin-order-remarks", orderNo] });
    },
    onError: (e: Error) => void message.error(e.message),
  });
  return (
    <Card size="small" title="内部备注">
      <List
        size="small"
        locale={{ emptyText: "暂无备注" }}
        dataSource={Array.isArray(remarks.data) ? remarks.data : []}
        renderItem={(r) => (
          <List.Item>
            {r.content}（{r.createdAt ? new Date(r.createdAt).toLocaleString("zh-CN") : ""} · 员工 {r.operatorId}）
          </List.Item>
        )}
      />
      {canRemark && <Space.Compact style={{ width: "100%", marginTop: 8 }}>
        <Input
          aria-label="新备注"
          maxLength={1000}
          value={text}
          placeholder="仅商家与平台可见"
          onChange={(e) => setText(e.target.value)}
        />
        <Button type="primary" disabled={!text.trim()} loading={add.isPending} onClick={() => add.mutate()}>
          添加
        </Button>
      </Space.Compact>}
    </Card>
  );
}
