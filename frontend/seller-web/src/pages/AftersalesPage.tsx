import { useQuery } from "@tanstack/react-query";
import { Input, Tabs } from "antd";
import { Link } from "react-router";
import { sellerApi, type S } from "../api";
import { t } from "../i18n";
import { AFTERSALE_REASON, AFTERSALE_STATUS, AFTERSALE_TYPE, label } from "../labels";
import { money, PageTable, PageTitle, Status, time } from "../ui/common";
import { pageOf, pageParam, useUrlState } from "../ui/useUrlState";

const VIEWS: Record<string, { label: string; query: { status?: string; queue?: string } }> = {
  review: { label: t("待处理"), query: { status: "WAIT_SELLER_AUDIT" } },
  inspect: { label: t("待验收"), query: { queue: "WAIT_INSPECT" } },
  intervening: { label: t("平台介入中"), query: { status: "INTERVENING" } },
  all: { label: t("全部"), query: {} },
};

export function AftersalesPage() {
  const [s, set] = useUrlState<"view" | "keyword" | "page">({ view: "review", keyword: undefined, page: undefined });
  const page = pageOf(s.page);
  const view = VIEWS[s.view!] ?? VIEWS.review;
  const q = useQuery({ queryKey: ["aftersales", s.view, s.keyword, page], queryFn: () => sellerApi.aftersales({ ...view.query, keyword: s.keyword, page }) });
  return (
    <>
      <PageTitle>{t("售后")}</PageTitle>
      <Tabs activeKey={s.view} items={Object.entries(VIEWS).map(([key, v]) => ({ key, label: v.label }))} onChange={(v) => set({ view: v, page: undefined })} />
      <Input.Search placeholder={t("售后单号或订单号")} allowClear defaultValue={s.keyword} style={{ width: 280, marginBottom: 16 }} onSearch={(v) => set({ keyword: v.trim(), page: undefined })} />
      <PageTable<S["SellerAftersaleRowJson"]>
        rowKey="aftersaleNo"
        query={q}
        page={page}
        onPage={(p) => set({ page: pageParam(p) })}
        columns={[
          { title: t("售后单号"), dataIndex: "aftersaleNo", render: (v) => <Link to={`/aftersales/${v}`}>{v}</Link> },
          { title: t("类型"), dataIndex: "type", render: (v) => label(AFTERSALE_TYPE, v) },
          { title: t("状态"), dataIndex: "status", render: (v) => <Status text={label(AFTERSALE_STATUS, v)} tone={v === "WAIT_SELLER_AUDIT" || v === "WAIT_SELLER_RECEIVE" ? "todo" : undefined} /> },
          { title: t("商品"), dataIndex: "title", render: (v) => <div style={{ maxWidth: 280 }}>{v}</div> },
          { title: t("原因"), dataIndex: "reasonCode", render: (v) => label(AFTERSALE_REASON, v) },
          { title: t("申请金额"), dataIndex: "applyAmount", align: "right", render: (v) => money(v) },
          { title: t("处理截止"), dataIndex: "deadline", render: (v) => time(v) },
          { title: t("申请时间"), dataIndex: "createdAt", render: (v) => time(v) },
        ]}
      />
    </>
  );
}
