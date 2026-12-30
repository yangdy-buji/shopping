import { useQuery } from "@tanstack/react-query";
import { App, Flex, Input, List, Select, Typography } from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { sellerApi, type S } from "../api";
import { t } from "../i18n";
import { label, OFFER_STATUS, REVIEW_STATUS } from "../labels";
import { useSession } from "../session";
import { Button } from "../ui/async";
import { money, PageTable, PageTitle, Status, Thumb, useSubmit } from "../ui/common";
import { PriceModal, StockModal } from "../ui/OfferModals";
import { pageOf, pageParam, useUrlState } from "../ui/useUrlState";

type Offer = S["SellerOfferRowJson"];

/** 批量操作的结果：全部成功提示一句，有失败的逐条说明原因。 */
export function useOfferBatch() {
  const { modal, message } = App.useApp();
  const submit = useSubmit();
  return async (action: "on-shelf" | "off-shelf" | "delete", rows: { offerId?: string; title?: string; sellerSku?: string }[], done: string) => {
    const r = await submit(() => sellerApi.offerBatch(action, rows.map((o) => o.offerId!)));
    if (!r) return false;
    const failed = r.value.failed ?? [];
    if (!failed.length) {
      message.success(done);
      return true;
    }
    modal.warning({
      title: t("{{ok}} 个成功，{{bad}} 个没有成功", { ok: r.value.succeeded?.length ?? 0, bad: failed.length }),
      content: (
        <List
          size="small"
          dataSource={failed}
          renderItem={(f) => {
            const row = rows.find((o) => o.offerId === f.offerId);
            return <List.Item>{`${row?.title ?? row?.sellerSku ?? f.offerId}: ${f.reason}`}</List.Item>;
          }}
        />
      ),
    });
    return false;
  };
}

export function OfferStatusTags({ o }: { o: Pick<Offer, "status" | "reviewStatus"> }) {
  return (
    <>
      <Status text={label(OFFER_STATUS, o.status)} tone={o.status === "ON_SHELF" ? "ok" : o.status === "BANNED" ? "bad" : undefined} />
      {o.reviewStatus !== "APPROVED" && <Status text={label(REVIEW_STATUS, o.reviewStatus)} tone={o.reviewStatus === "REJECTED" ? "bad" : "todo"} />}
    </>
  );
}

export function OffersPage() {
  const [s, set] = useUrlState<"status" | "keyword" | "page">({ status: undefined, keyword: undefined, page: undefined });
  const page = pageOf(s.page);
  const q = useQuery({ queryKey: ["offers", s.status, s.keyword, page], queryFn: () => sellerApi.offers({ status: s.status, keyword: s.keyword, page }) });
  const [selected, setSelected] = useState<string[]>([]);
  const [price, setPrice] = useState<Offer>();
  const [stock, setStock] = useState<Offer>();
  const batch = useOfferBatch();
  const { modal } = App.useApp();
  const suspended = useSession().data?.sellerStatus === "SUSPENDED";
  const rows = (q.data?.items ?? []).filter((o) => selected.includes(o.offerId!));
  const run = async (action: "on-shelf" | "off-shelf" | "delete", done: string) => {
    await batch(action, rows, done);
    setSelected([]);
  };
  return (
    <>
      <PageTitle
        extra={
          <Flex gap={8}>
            <Link to="/products/submissions"><Button>{t("提交记录")}</Button></Link>
            <Link to="/products/new"><Button type="primary">{t("发布商品")}</Button></Link>
          </Flex>
        }
      >
        {t("商品管理")}
      </PageTitle>
      <Flex gap={8} wrap style={{ marginBottom: 16 }}>
        <Select
          aria-label={t("状态")}
          allowClear
          placeholder={t("全部状态")}
          style={{ width: 160 }}
          value={s.status}
          onChange={(v?: string) => set({ status: v, page: undefined })}
          options={Object.entries(OFFER_STATUS).map(([value, l]) => ({ value, label: l }))}
        />
        <Input.Search placeholder={t("商品名或商家货号")} allowClear defaultValue={s.keyword} style={{ width: 280 }} onSearch={(v) => set({ keyword: v.trim(), page: undefined })} />
        <Button disabled={!rows.length || suspended} onClick={() => run("on-shelf", t("已上架"))}>{t("上架")}</Button>
        <Button disabled={!rows.length} onClick={() => run("off-shelf", t("已下架"))}>{t("下架")}</Button>
        <Button
          disabled={!rows.length}
          onClick={() => modal.confirm({ title: t("删除选中的 {{n}} 个商品？", { n: rows.length }), content: t("在售的商品要先下架。删除后不能恢复。"), okText: t("删除"), onOk: () => run("delete", t("已删除")) })}
        >
          {t("删除")}
        </Button>
      </Flex>
      <PageTable<Offer>
        rowKey="offerId"
        query={q}
        page={page}
        onPage={(p) => set({ page: pageParam(p) })}
        rowSelection={{ selectedRowKeys: selected, onChange: (keys) => setSelected(keys as string[]) }}
        columns={[
          {
            title: t("商品"),
            render: (_, o) => (
              <Flex gap={12} align="center" style={{ maxWidth: 420 }}>
                <Thumb src={o.mainImage} />
                <div>
                  <Link to={`/products/${o.offerId}`}>{o.title ?? o.sellerSku ?? t("未命名")}</Link>
                  <div className="muted">{o.sellerSku}</div>
                </div>
              </Flex>
            ),
          },
          {
            title: t("状态"),
            render: (_, o) => (
              <>
                <OfferStatusTags o={o} />
                {(o.banReason || (o.reviewStatus === "REJECTED" && o.reviewNote)) && <Typography.Paragraph type="danger" style={{ margin: 0, maxWidth: 240 }}>{o.banReason ?? o.reviewNote}</Typography.Paragraph>}
              </>
            ),
          },
          { title: t("售价"), align: "right", render: (_, o) => !o.productId ? "—" : <Button type="link" onClick={() => setPrice(o)}>{o.price ? money(o.price) : t("去定价")}</Button> },
          { title: t("可售库存"), align: "right", render: (_, o) => !o.productId ? "—" : <Button type="link" onClick={() => setStock(o)}>{o.stock?.available ?? "0"}</Button> },
          { title: t("操作"), render: (_, o) => <Link to={`/products/${o.offerId}`}>{t("查看")}</Link> },
        ]}
      />
      {price && <PriceModal offerId={price.offerId!} current={price.price} onClose={() => setPrice(undefined)} />}
      {stock && <StockModal offerId={stock.offerId!} stock={stock.stock} onClose={() => setStock(undefined)} />}
    </>
  );
}
