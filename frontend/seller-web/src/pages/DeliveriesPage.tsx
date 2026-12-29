import { useQuery } from "@tanstack/react-query";
import { Input, Tabs } from "antd";
import { Link } from "react-router";
import { sellerApi, type S } from "../api";
import { t } from "../i18n";
import { DELIVERY_STATUS, label } from "../labels";
import { PageTable, PageTitle, Status, time } from "../ui/common";
import { pageOf, pageParam, useUrlState } from "../ui/useUrlState";

const TABS = [
  { key: "TO_SHIP", label: t("待发货") },
  { key: "OVERDUE", label: t("已超时") },
  { key: "SHIPPED_NO_PICKUP", label: t("已发货未揽收") },
  { key: "SELLER_SHIPPED", label: t("已发货") },
  { key: "ALL", label: t("全部") },
];

export function DeliveriesPage() {
  const [s, set] = useUrlState<"tab" | "keyword" | "page">({ tab: "TO_SHIP", keyword: undefined, page: undefined });
  const page = pageOf(s.page);
  const q = useQuery({ queryKey: ["deliveries", s.tab, s.keyword, page], queryFn: () => sellerApi.deliveries({ tab: s.tab!, keyword: s.keyword, page }) });
  return (
    <>
      <PageTitle>{t("发货")}</PageTitle>
      <Tabs activeKey={s.tab} items={TABS} onChange={(tab) => set({ tab, page: undefined })} />
      <Input.Search placeholder={t("订单号或运单号")} allowClear defaultValue={s.keyword} style={{ width: 280, marginBottom: 16 }} onSearch={(v) => set({ keyword: v.trim(), page: undefined })} />
      <PageTable<S["SellerDeliveryRowJson"]>
        rowKey="deliveryNo"
        query={q}
        page={page}
        onPage={(p) => set({ page: pageParam(p) })}
        columns={[
          { title: t("订单号"), dataIndex: "orderNo", render: (v) => <Link to={`/orders/${v}`}>{v}</Link> },
          { title: t("商品"), dataIndex: "items", render: (v) => <div style={{ maxWidth: 360 }}>{v}</div> },
          { title: t("寄往"), dataIndex: "destination" },
          {
            title: t("状态"),
            render: (_, r) => (
              <>
                <Status text={label(DELIVERY_STATUS, r.status)} tone={r.status === "PENDING_SELLER_SHIP" || r.status === "PARTIALLY_SHIPPED" ? "todo" : undefined} />
                {r.addressChanged && <Status text={t("买家改过地址")} tone="bad" />}
              </>
            ),
          },
          { title: t("最晚发货"), dataIndex: "shipBy", render: (v) => time(v) },
          { title: t("运单号"), dataIndex: "trackingNo", render: (v) => v || "—" },
          { title: t("操作"), render: (_, r) => <Link to={`/orders/${r.orderNo}`}>{r.status === "PENDING_SELLER_SHIP" || r.status === "PARTIALLY_SHIPPED" ? t("去发货") : t("查看")}</Link> },
        ]}
      />
    </>
  );
}
