import { useQuery } from "@tanstack/react-query";
import { Flex, Input, Select } from "antd";
import { Link } from "react-router";
import { sellerApi, type S } from "../api";
import { t } from "../i18n";
import { label, ORDER_STATUS } from "../labels";
import { money, PageTable, PageTitle, Status, time } from "../ui/common";
import { pageOf, pageParam, useUrlState } from "../ui/useUrlState";

export function OrdersPage() {
  const [s, set] = useUrlState<"status" | "keyword" | "page">({ status: undefined, keyword: undefined, page: undefined });
  const page = pageOf(s.page);
  const q = useQuery({ queryKey: ["orders", s.status, s.keyword, page], queryFn: () => sellerApi.orders({ status: s.status, keyword: s.keyword, page }) });
  return (
    <>
      <PageTitle>{t("订单")}</PageTitle>
      <Flex gap={8} wrap style={{ marginBottom: 16 }}>
        <Select
          aria-label={t("状态")}
          allowClear
          placeholder={t("全部状态")}
          style={{ width: 160 }}
          value={s.status}
          onChange={(v?: string) => set({ status: v, page: undefined })}
          options={Object.entries(ORDER_STATUS).map(([value, l]) => ({ value, label: l }))}
        />
        <Input.Search placeholder={t("订单号")} allowClear defaultValue={s.keyword} style={{ width: 280 }} onSearch={(v) => set({ keyword: v.trim(), page: undefined })} />
      </Flex>
      <PageTable<S["SellerOrderRowJson"]>
        rowKey="orderNo"
        query={q}
        page={page}
        onPage={(p) => set({ page: pageParam(p) })}
        columns={[
          { title: t("订单号"), dataIndex: "orderNo", render: (v) => <Link to={`/orders/${v}`}>{v}</Link> },
          { title: t("状态"), dataIndex: "status", render: (v) => <Status text={label(ORDER_STATUS, v)} tone={v === "WAIT_SHIP" ? "todo" : v === "COMPLETED" ? "ok" : undefined} /> },
          { title: t("商品"), dataIndex: "itemSummary", render: (v) => <div style={{ maxWidth: 320 }}>{v}</div> },
          { title: t("买家"), dataIndex: "buyer", render: (v?: string) => (v?.startsWith("user#") ? t("用户 {{tail}}", { tail: v.slice(-4) }) : v) },
          { title: t("实付"), dataIndex: "payAmount", align: "right", render: (v) => money(v) },
          { title: t("下单时间"), dataIndex: "createdAt", render: (v) => time(v) },
          { title: t("最晚发货"), dataIndex: "shipBy", render: (v, r) => (r.status === "WAIT_SHIP" ? time(v) : "—") },
        ]}
      />
    </>
  );
}
