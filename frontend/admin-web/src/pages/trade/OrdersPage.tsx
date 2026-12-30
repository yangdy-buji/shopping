import { businessDayStart, moneyText, useBusinessZone, useChinaSite } from "../../site";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useStaffSession } from "../../session";
import { Avatar, Button, Card, DatePicker, Descriptions, Drawer, Form, Input, List, Select, Space, Table, Tabs, Tag, Timeline, Tooltip, Typography, message } from "antd";
import dayjs, { type Dayjs } from "dayjs";
import { useMemo, useState } from "react";
import { Link } from "react-router";
import { hasPermission } from "../../menu";
import { tradeAdminApi, type OrderFilter, type OrderRow } from "../../api";
import { RecognitionCard } from "../settlement/RecognitionCard";
import { DelayNoticesCard } from "./DelayNoticesCard";
import { OrderOpsPanel } from "./OrderOpsPanel";
import { t as tr } from "../../i18n";
import { pageOf, pageParam, useUrlState } from "../../ui/useUrlState";
import { formatSiteTime } from "../../siteTime";
import { SellerSelect, useSellerOptions } from "../merchant/sellerOptions";

/** 订单行类型（pricing-core ItemType）的显示名；未知值原样显示（cn-trial 复测：抽屉里显示 GOODS）。 */
const ITEM_TYPE: Record<string, string> = { GOODS: tr("商品"), GIFT: tr("赠品"), SERVICE: tr("服务") };

/** 子单状态（后台文案）。 */
export const ORDER_STATUS: Record<string, { label: string; color: string }> = {
  WAIT_PAY: { label: tr("待支付"), color: "orange" },
  WAIT_SHIP: { label: tr("待发货"), color: "blue" },
  SHIPPED: { label: tr("已发货"), color: "cyan" },
  COMPLETED: { label: tr("已完成"), color: "green" },
  CLOSED: { label: tr("已关闭"), color: "default" },
};

/** 测试标（ExtAudience.TEST）：打在商品、会员与订单上是同一个编码。 */
const TEST_TAG = "plat.test";
const ORDER_TAG_FILTER = [{ value: TEST_TAG, label: tr("只看测试单") }];

const money = (m?: { amount?: string; currency?: string }) => moneyText(m);

/** 时间线节点：接口给的是买家端英文标签（OrderViews），后台按中文显示（后台验收 2026-12-18）。 */
const TIMELINE_LABEL: Record<string, string> = {
  Ordered: tr("下单"),
  Paid: tr("付款"),
  Shipped: tr("发货"),
  Delivered: tr("签收"),
  Completed: tr("完成"),
  "Cancellation requested": tr("申请取消"),
  Canceled: tr("取消"),
};

/**
 * 买家端副标题（OrderViews.subText，美国站为英文）在后台的显示：待支付时不显示（已有“付款截止”），
 * 已知的英文短语换成中文，预计送达保留日期；其他（中国站已是中文）原样显示。
 */
export function adminSubText(subText: string | undefined, status: string | undefined): string | undefined {
  if (!subText || status === "WAIT_PAY") return undefined;
  const fixed: Record<string, string> = {
    Refunded: tr("已退款"),
    "Partially refunded": tr("部分退款"),
    "Cancellation requested": tr("取消处理中"),
    "Canceled. The payment was returned through your card issuer.": tr("已取消，款项已由发卡行退回"),
  };
  if (fixed[subText]) return fixed[subText];
  const arrives = /^Arrives (by )?(.+)$/.exec(subText);
  if (arrives) return tr("预计送达：{{date}}", { date: (arrives[1] ? tr("{{date}} 前", { date: arrives[2] }) : arrives[2]) });
  return subText;
}

/** 优惠类金额（接口为正数）：显示为减项。 */
function minus(m?: { amount?: string; currency?: string }) {
  return m?.amount ? `-${moneyText(m)}` : "—";
}

/**
 * 订单查询（管理后台 #10）：按订单号（父单号、子单号或后几位，服务端按前缀判断）、买家 id、状态筛选；详情含收货人（默认脱敏，持有 user:read 显示明文）、
 * 商品与价格明细、支付方式、时间线与状态日志。迭代 3：运营操作（强制关单、代取消、代改地址、代为完成、延后完成，按 OrderActionPolicy 展示），
 * 持有 settlement:read 时显示该子单的收入确认核对。
 */
type OrderForm = Omit<OrderFilter, "parentOrderNo" | "createdFrom" | "createdTo"> & { range?: [Dayjs | null, Dayjs | null] | null };

/** 订单号太短：少于 4 位数字（可带 S / P 前缀）命中太多，不查。 */
const ORDER_NO_TOO_SHORT = /^[SP]?\d{0,3}$/i;

/** 地址栏参数：parentOrderNo 只为旧链接保留，查询后并入 orderNo。筛选项、下单业务日 from / to（yyyy-MM-dd）、页码、打开的订单详情。 */
const URL_DEFAULTS = {
  orderNo: undefined,
  parentOrderNo: undefined,
  userId: undefined,
  product: undefined,
  tag: undefined,
  sellerId: undefined,
  status: undefined,
  from: undefined,
  to: undefined,
  page: undefined,
  detail: undefined,
};
const isDay = (v?: string): v is string => !!v && /^\d{4}-\d{2}-\d{2}$/.test(v) && dayjs(v).isValid();

export function OrdersPage() {
  const zone = useBusinessZone();
  // 筛选、页码、打开的详情都在地址栏（刷新、发链接不丢；外部 review 2026-12-19）。日期存业务日 yyyy-MM-dd；
  // 买家邮箱是个人信息，不进地址，只留在页面状态里
  const [q, setQ] = useUrlState(URL_DEFAULTS);
  const [buyerEmail, setBuyerEmail] = useState<string>();
  const page = pageOf(q.page);
  const { hasSellers, sellers, nameOf } = useSellerOptions();
  const setPage = (p: number) => setQ({ page: pageParam(p) });
  const open = q.detail;
  const setOpen = (orderNo?: string) => setQ({ detail: orderNo });
  // 日期按站点业务日：开始日 0 点到结束日次日 0 点（不含）
  const filter = useMemo<OrderFilter>(
    () => ({
      orderNo: q.orderNo,
      parentOrderNo: q.parentOrderNo,
      userId: q.userId,
      status: q.status,
      product: q.product,
      tag: q.tag,
      sellerId: q.sellerId,
      buyerEmail,
      createdFrom: isDay(q.from) ? businessDayStart(q.from, zone).toISOString() : undefined,
      createdTo: isDay(q.to) ? businessDayStart(dayjs(q.to).add(1, "day").format("YYYY-MM-DD"), zone).toISOString() : undefined,
    }),
    [q.orderNo, q.parentOrderNo, q.userId, q.status, q.product, q.tag, q.sellerId, q.from, q.to, buyerEmail, zone],
  );
  const orders = useQuery({ queryKey: ["admin-orders", filter, page], queryFn: () => tradeAdminApi.orders(filter, page) });
  // 按邮箱查询时导出用解析出的买家 id（邮箱不进 URL）；邮箱查无此人时不导出
  const emailUnresolved = !!filter.buyerEmail && !orders.data?.buyerUserId;
  const csvFilter: OrderFilter = filter.buyerEmail ? { ...filter, buyerEmail: undefined, userId: orders.data?.buyerUserId } : filter;
  return (
    <Card title={tr("订单查询")}>
      <Form<OrderForm>
        layout="inline"
        style={{ marginBottom: 16, rowGap: 8 }}
        initialValues={{
          orderNo: q.orderNo ?? q.parentOrderNo,
          userId: q.userId,
          product: q.product,
          tag: q.tag,
          sellerId: q.sellerId,
          status: q.status,
          range: isDay(q.from) || isDay(q.to) ? [isDay(q.from) ? dayjs(q.from) : null, isDay(q.to) ? dayjs(q.to) : null] : undefined,
        }}
        onFinish={({ range, ...v }) => {
          setBuyerEmail(v.buyerEmail?.trim() || undefined);
          setQ({
            orderNo: v.orderNo?.trim() || undefined,
            parentOrderNo: undefined,
            userId: v.userId?.trim() || undefined,
            product: v.product?.trim() || undefined,
            tag: v.tag || undefined,
            sellerId: v.sellerId || undefined,
            status: v.status || undefined,
            from: range?.[0]?.format("YYYY-MM-DD"),
            to: range?.[1]?.format("YYYY-MM-DD"),
            page: undefined,
          });
        }}
      >
        <Form.Item
          name="orderNo"
          normalize={(v?: string) => v?.trim()}
          validateTrigger="onSubmit"
          rules={[
            {
              validator: (_, v?: string) =>
                v && ORDER_NO_TOO_SHORT.test(v) ? Promise.reject(new Error(tr("至少输入 4 位数字"))) : Promise.resolve(),
            },
          ]}
        >
          <Input allowClear aria-label={tr("订单号")} placeholder={tr("子单号 / 父单号 / 后 4 位")} style={{ width: 240 }} />
        </Form.Item>
        <Form.Item name="buyerEmail" normalize={(v?: string) => v?.trim()} rules={[{ type: "email", message: tr("邮箱格式不对") }]}>
          <Input allowClear aria-label={tr("买家邮箱")} placeholder={tr("买家邮箱（完整）")} style={{ width: 220 }} />
        </Form.Item>
        <Form.Item name="userId">
          <Input allowClear aria-label={tr("买家 ID")} placeholder={tr("买家 ID")} style={{ width: 160 }} />
        </Form.Item>
        <Form.Item name="product">
          <Input allowClear aria-label={tr("商品")} placeholder={tr("商品标题 / offerId / 产品 ID")} style={{ width: 220 }} />
        </Form.Item>
        <Form.Item name="range">
          <DatePicker.RangePicker allowEmpty={[true, true]} aria-label={tr("下单日期")} placeholder={[tr("下单开始日"), tr("下单结束日")]} />
        </Form.Item>
        <Form.Item name="status">
          <Select
            allowClear
            aria-label={tr("状态")}
            style={{ width: 160 }}
            placeholder={tr("全部状态")}
            options={Object.entries(ORDER_STATUS).map(([value, s]) => ({ value, label: s.label }))}
          />
        </Form.Item>
        <Form.Item name="tag">
          <Select allowClear aria-label={tr("订单标")} style={{ width: 160 }} placeholder={tr("全部订单")} options={ORDER_TAG_FILTER} />
        </Form.Item>
        {hasSellers && (
          <Form.Item name="sellerId">
            <SellerSelect sellers={sellers} />
          </Form.Item>
        )}
        <Space>
          <Button type="primary" htmlType="submit">
            {tr("查询")}</Button>
          {/* 导出按当前筛选（已点“查询”的条件），买家掩码、邮编只留前 3 位，最多 10000 行（iteration-4 #336） */}
          {emailUnresolved ? (
            <Tooltip title={tr("没有这个邮箱的注册买家")}>
              <Button disabled>{tr("导出 CSV")}</Button>
            </Tooltip>
          ) : (
            <Button href={tradeAdminApi.ordersCsvUrl(csvFilter)}>{tr("导出 CSV")}</Button>
          )}
        </Space>
      </Form>
      <Table<OrderRow>
        rowKey="orderNo"
        loading={orders.isPending}
        dataSource={orders.data?.items}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1300, y: "calc(100vh - 350px)" }}
        pagination={{ current: page, pageSize: 20, total: orders.data?.total, onChange: setPage, showSizeChanger: false, showTotal: (n) => tr("共 {{n}} 条", { n }) }}
        columns={[
          { title: tr("子单号"), dataIndex: "orderNo", width: 220, ellipsis: true, render: (v: string) => <Button type="link" size="small" style={{ padding: 0 }} onClick={() => setOpen(v)}>{v}</Button> },
          { title: tr("父单号"), dataIndex: "parentOrderNo", width: 230, ellipsis: true, render: (v: string) => <span style={{ whiteSpace: "nowrap" }}>{v}</span> },
          { title: tr("状态"), dataIndex: "status", width: 140, render: (v: string, r) => (
            <Space size={0}>
              <Tag color={ORDER_STATUS[v]?.color}>{ORDER_STATUS[v]?.label ?? v}</Tag>
              {r.tags?.includes(TEST_TAG) && <Tag color="purple">{tr("测试单")}</Tag>}
            </Space>
          ) },
          {
            title: tr("商品"),
            dataIndex: "itemSummary",
            width: 240,
            ellipsis: { showTitle: false },
            render: (v: string | undefined, r) =>
              v ? (
                <Tooltip title={v}>
                  <span>{v}</span>
                  {(r.itemCount ?? 0) > 1 ? <Typography.Text type="secondary">{tr(" 等 {{n}} 行", { n: r.itemCount })}</Typography.Text> : null}
                </Tooltip>
              ) : (
                "—"
              ),
          },
          ...(hasSellers ? [{ title: tr("商家"), dataIndex: "sellerId", width: 140, ellipsis: true, render: nameOf }] : []),
          { title: tr("买家"), key: "buyer", width: 180, render: (_: unknown, r) => <BuyerCell row={r} /> },
          { title: tr("件数"), dataIndex: "itemCount", width: 70, align: "right" },
          { title: tr("实付"), dataIndex: "payAmount", width: 110, align: "right", render: money },
          { title: tr("下单时间"), dataIndex: "createdAt", width: 170, render: (v: string) => <span style={{ whiteSpace: "nowrap" }}>{v ? formatSiteTime(v) : ""}</span> },
        ]}
      />
      {open && <OrderDrawer orderNo={open} onClose={() => setOpen(undefined)} />}
    </Card>
  );
}

/** 买家：头像（没有时用名字首字）与名字；名字优先昵称，其次掩码邮箱；都没有时用 ID 后 4 位。完整 ID 在悬停提示里，可复制（变更 iteration-5 #1076）。 */
function BuyerCell({ row }: { row: OrderRow }) {
  // 收货人没有邮箱时（中国站）服务端给的是 user#<id>，太长且没有意义，不显示
  const email = row.buyerMasked?.startsWith("user#") ? undefined : row.buyerMasked;
  const name = row.buyerNickname ?? email ?? (row.buyerId ? tr("买家 {{tail}}", { tail: row.buyerId.slice(-4) }) : "—");
  return (
    <Tooltip
      title={row.buyerId && (
        <Typography.Text copyable={{ text: row.buyerId }} style={{ color: "inherit" }}>
          {tr("买家 ID：{{id}}", { id: row.buyerId })}
        </Typography.Text>
      )}
    >
      <Space size={8}>
        <Avatar size={28} src={row.buyerAvatarUrl || undefined} alt="">{Array.from(name)[0]?.toUpperCase()}</Avatar>
        <div>
          <div>{name}</div>
          {row.buyerNickname && email ? <Typography.Text type="secondary" style={{ fontSize: 12 }}>{email}</Typography.Text> : null}
        </div>
      </Space>
    </Tooltip>
  );
}

function OrderDrawer({ orderNo, onClose }: { orderNo: string; onClose: () => void }) {
  const detail = useQuery({ queryKey: ["admin-order", orderNo], queryFn: () => tradeAdminApi.order(orderNo) });
  const logs = useQuery({ queryKey: ["admin-order-logs", orderNo], queryFn: () => tradeAdminApi.logs(orderNo) });
  const china = useChinaSite();
  const { hasSellers, nameOf } = useSellerOptions();
  const d = detail.data;
  // 卡校验等支付风控信息在“支付与退款”页（payment:read），订单详情只给有该权限的人一个跳转，不放宽权限（决定 A1 后续）
  const canSeePayment = hasPermission("payment:read", new Set(useStaffSession().data?.permissions ?? []));
  // 州规定费用只有美国站有；中国站价内含税，“税”为价内税额（cn-trial 走查 #24）
  const chinaSite = useChinaSite();
  return (
    <Drawer
      title={tr("订单 {{orderNo}}", { orderNo })}
      open
      onClose={onClose}
      size="large"
      destroyOnHidden
      extra={
        canSeePayment && d?.parentOrderNo ? (
          <Link to={`/payment/ops?tab=orders&keyword=${encodeURIComponent(d.parentOrderNo)}`}>{tr("查看支付风控")}</Link>
        ) : null
      }
    >
      {d && (
        <Space direction="vertical" size={16} style={{ width: "100%" }}>
          <OrderOpsPanel detail={d} />
          {adminSubText(d.subText, d.status) && <Tag>{adminSubText(d.subText, d.status)}</Tag>}
          <Descriptions column={3} size="small" bordered>
            <Descriptions.Item label={tr("状态")}>
              <Tag color={ORDER_STATUS[d.status ?? ""]?.color}>{d.statusText}</Tag>
            </Descriptions.Item>
            <Descriptions.Item label={tr("父单号")}>{d.parentOrderNo}</Descriptions.Item>
            {hasSellers && <Descriptions.Item label={tr("商家")}>{nameOf(d.sellerId)}</Descriptions.Item>}
            <Descriptions.Item label={tr("收货人")}>{d.receiver ? `${d.receiver.name} ${d.receiver.phone ?? ""}` : "—"}</Descriptions.Item>
            <Descriptions.Item label={tr("地址")}>{receiverAddressText(d.receiver, china)}</Descriptions.Item>
            <Descriptions.Item label={tr("支付方式")}>{paymentBriefText(d.paymentMethodBrief)}</Descriptions.Item>
            {d.status === "WAIT_PAY" && (
              <Descriptions.Item label={tr("付款截止")}>{d.payDeadline ? formatSiteTime(d.payDeadline) : "—"}</Descriptions.Item>
            )}
            {d.closeReason && <Descriptions.Item label={tr("关闭原因")}>{d.closeReason}</Descriptions.Item>}
          </Descriptions>
          <Tabs
            items={[
              {
                key: "lines",
                label: tr("商品与金额"),
                children: (
                  <Space direction="vertical" size={16} style={{ width: "100%" }}>
                    <Table
                      rowKey="itemId"
                      size="small"
                      pagination={false}
                      dataSource={d.lines}
                      columns={[
                        { title: tr("商品"), dataIndex: "title" },
                        { title: tr("规格"), dataIndex: "saleAttrs", render: (v: string[]) => (v ?? []).join(" / ") },
                        { title: tr("类型"), dataIndex: "itemType", render: (v: string) => ITEM_TYPE[v] ?? v },
                        { title: tr("单价"), dataIndex: "unitPrice", render: money },
                        { title: tr("数量"), dataIndex: "quantity" },
                        { title: tr("实付"), dataIndex: "payAmount", render: money },
                      ]}
                    />
                    {d.price && (
                      <Descriptions column={3} size="small" title={tr("金额")}>
                        <Descriptions.Item label={tr("商品")}>{money(d.price.itemAmount)}</Descriptions.Item>
                        <Descriptions.Item label={tr("运费")}>{money(d.price.freight)}</Descriptions.Item>
                        <Descriptions.Item label={tr("税")}>{money(d.price.tax)}</Descriptions.Item>
                        {!chinaSite && <Descriptions.Item label={tr("州规定费用")}>{money(d.price.regulatoryFee)}</Descriptions.Item>}
                        {/* 优惠逐项列出，否则包邮订单看起来“付了运费”、各项加不出实付（变更 iteration-5 #697） */}
                        <Descriptions.Item label={tr("订单优惠")}>{minus(d.price.orderPromo)}</Descriptions.Item>
                        <Descriptions.Item label={tr("优惠券")}>{minus(d.price.coupon)}</Descriptions.Item>
                        <Descriptions.Item label={tr("运费优惠")}>{minus(d.price.shippingDiscount)}</Descriptions.Item>
                        <Descriptions.Item label={tr("实付")}>{money(d.price.payAmount)}</Descriptions.Item>
                      </Descriptions>
                    )}
                    <RecognitionCard orderNo={orderNo} />
                  </Space>
                ),
              },
              {
                key: "timeline",
                label: tr("时间线与日志"),
                forceRender: true,
                children: (
                  <Space direction="vertical" size={16} style={{ width: "100%" }}>
                    {(d.timeline ?? []).length > 0 && (
                      <Descriptions column={3} size="small" title={tr("时间线")}>
                        {(d.timeline ?? []).map((t) => (
                          <Descriptions.Item key={t.label} label={TIMELINE_LABEL[t.label ?? ""] ?? t.label}>
                            {t.at ? formatSiteTime(t.at) : ""}
                          </Descriptions.Item>
                        ))}
                      </Descriptions>
                    )}
                    <DelayNoticesCard orderNo={orderNo} />
                    <Card size="small" title={tr("状态日志")}>
                      <Timeline
                        items={(logs.data ?? []).map((l) => ({
                          children: `${l.at ? formatSiteTime(l.at) : ""} ${l.event} ${l.from ?? ""} → ${l.to ?? ""}（${l.operatorType}）`,
                        }))}
                      />
                    </Card>
                  </Space>
                ),
              },
              {
                key: "remarks",
                label: tr("内部备注"),
                forceRender: true,
                children: <RemarksCard orderNo={orderNo} />,
              },
            ]}
          />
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
    <Card size="small" title={tr("内部备注")}>
      <List
        size="small"
        locale={{ emptyText: tr("暂无备注") }}
        dataSource={Array.isArray(remarks.data) ? remarks.data : []}
        renderItem={(r) => (
          <List.Item>
            {r.content}（{r.createdAt ? formatSiteTime(r.createdAt) : ""} {" "}{tr("· 员工")}{" "}{r.operatorId}）
          </List.Item>
        )}
      />
      {canRemark && <Space.Compact style={{ width: "100%", marginTop: 8 }}>
        <Input
          aria-label={tr("新备注")}
          maxLength={1000}
          value={text}
          placeholder={tr("仅商家与平台可见")}
          onChange={(e) => setText(e.target.value)}
        />
        <Button type="primary" disabled={!text.trim()} loading={add.isPending} onClick={() => add.mutate()}>
          {tr("添加")}</Button>
      </Space.Compact>}
    </Card>
  );
}

/** 支付方式摘要：服务端写的是买家可见的英文（PaymentLabels）；零元单 “No payment needed” 在后台显示中文（变更 iteration-5 #781）。 */
export function paymentBriefText(brief?: string | null): string {
  if (!brief) return "—";
  if (brief === "No payment needed") return tr("无需支付（券抵扣）");
  // 国内渠道名（服务端 PaymentLabels；早期订单存的是 “Wechat Pay”）
  const channel = brief.trim().toLowerCase();
  if (channel === "wechat pay") return tr("微信支付");
  if (channel === "alipay") return tr("支付宝");
  return brief;
}

/**
 * 收货地址一行：中国站的 address 已是“省 市 区 详细地址”（脱敏时为 ***，再带省份），后接邮编（选填）；
 * 美国站 “line1, City” 后接州与邮编。空值不显示（原来缺邮编时显示 null）。
 */
export function receiverAddressText(
  r: { address?: string | null; state?: string | null; zip?: string | null } | null | undefined,
  china: boolean,
): string {
  if (!r) return "—";
  const masked = r.address === "***";
  const parts = china && !masked ? [r.address, r.zip] : [r.address, r.state, r.zip];
  return parts.filter((x) => x && x.trim().length > 0).join(" ") || "—";
}
