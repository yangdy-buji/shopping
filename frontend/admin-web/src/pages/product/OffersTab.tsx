import { useQuery, useQueryClient } from "@tanstack/react-query";
import {
  App,
  Card,
  Input,
  List,
  Modal,
  Popconfirm,
  Select,
  Space,
  Table,
  Tag,
  Typography,
} from "antd";
import { Button } from "../../ui/async";
import { useMemo, useState } from "react";
import { Link } from "react-router";
import { type AdminComponents, request } from "@yuanyuan/api-client";
import { offerApi, type OfferItem } from "../../api";
import { t } from "../../i18n";
import { OFFER_STATUS, REVIEW_STATUS, useFail } from "./offerShared";
import { moneyText } from "../../site";
import { OfferDrawer, NewOfferDrawer } from "./OfferDrawers";
import { pageOf, pageParam, useUrlState } from "../../ui/useUrlState";

/** 地址栏参数：状态、关键字、标签、页码、正在编辑的商品（offerId）。 */
const URL_DEFAULTS = { status: undefined, keyword: undefined, tag: undefined, page: undefined, detail: undefined };

/** 列表行：一个 offer，或同一产品多个规格合成的分组行（children 是各规格）。 */
export type OfferRow = OfferItem & { groupKey?: string; variantCount?: number; minPrice?: OfferItem["unitPrice"]; maxPrice?: OfferItem["unitPrice"]; children?: OfferItem[] };

/**
 * 同一款（family）的多个规格合成一行，展开看规格（后台验收 2026-12-18 D4）。产品库里每个规格是一个产品、同款共用 familyId，
 * 所以按款分组；没有款的按产品。只有一个规格的款、还没有产品的 offer 照常一行。
 * 分组行的标题是款名，价格是本页这些规格的区间，库存是合计。分组只在当前页内做（列表按 offer 分页）。
 */
export function groupByProduct(items: OfferItem[]): OfferRow[] {
  const keyOf = (o: OfferItem) => (o.familyId ? `f:${o.familyId}` : o.productId ? `p:${o.productId}` : undefined);
  const byKey = new Map<string, OfferItem[]>();
  for (const o of items) {
    const k = keyOf(o);
    if (k) byKey.set(k, [...(byKey.get(k) ?? []), o]);
  }
  const out: OfferRow[] = [];
  const done = new Set<string>();
  for (const o of items) {
    const k = keyOf(o);
    const group = k ? byKey.get(k)! : [o];
    if (group.length < 2) {
      out.push(o);
      continue;
    }
    if (done.has(k!)) continue;
    done.add(k!);
    const prices = group.map((g) => g.unitPrice).filter((p): p is NonNullable<typeof p> => !!p?.amount);
    const sorted = [...prices].sort((a, b) => Number(a.amount) - Number(b.amount));
    const stocks = group.map((g) => g.available).filter((v): v is number => v != null);
    out.push({
      groupKey: k,
      productId: o.familyId ? undefined : o.productId,
      familyId: o.familyId,
      title: o.familyName ?? o.title,
      mainImage: group.find((g) => g.mainImage)?.mainImage,
      variantCount: group.length,
      minPrice: sorted[0],
      maxPrice: sorted[sorted.length - 1],
      available: stocks.length ? stocks.reduce((a, b) => a + Number(b), 0) : undefined,
      children: group,
    });
  }
  return out;
}

type BatchKind = "on" | "off" | "delete";

/** 批量操作的文案（上架、下架、删除）。 */
const BATCH: Record<BatchKind, { title: (n: number) => string; ok: string; hint: string; result: string }> = {
  on: { title: (n) => t("批量上架 {{n}} 件商品", { n }), ok: t("确认上架"), hint: t("逐件按上架条件判定（内容审核、售价、库存等），不满足的不上架并给出原因。"), result: t("批量上架结果") },
  off: { title: (n) => t("批量下架 {{n}} 件商品", { n }), ok: t("确认下架"), hint: t("已付款未发货的订单照常履约；不在售的商品会给出失败原因。"), result: t("批量下架结果") },
  delete: { title: (n) => t("批量删除 {{n}} 件商品", { n }), ok: t("确认删除"), hint: t("删除后不能恢复；历史订单照常可查。在售的商品须先下架。"), result: t("批量删除结果") },
};

const isGroup = (r: OfferRow) => !!r.groupKey;

function priceText(r: OfferRow) {
  if (!isGroup(r)) return r.unitPrice?.amount ? moneyText(r.unitPrice) : "—";
  if (!r.minPrice) return "—";
  return r.minPrice.amount === r.maxPrice?.amount ? moneyText(r.minPrice) : `${moneyText(r.minPrice)} – ${moneyText(r.maxPrice)}`;
}

/** 商品管理“商品”页签（从 OffersPage 拆出）。 */
export function OffersTab() {
  const { message } = App.useApp();
  const fail = useFail();
  const qc = useQueryClient();
  // 筛选、页码、正在编辑的商品都在地址栏（刷新、发链接不丢；外部 review 2026-12-19）
  const [q, setQ] = useUrlState(URL_DEFAULTS);
  const { status, keyword, tag } = q;
  const page = pageOf(q.page);
  const editing = q.detail;
  const setEditing = (offerId?: string) => setQ({ detail: offerId });
  const [creating, setCreating] = useState(false);
  const offers = useQuery({ queryKey: ["offers", status, keyword, tag, page], queryFn: () => offerApi.list({ status, keyword, tag, page }) });
  // 按标签筛选（变更 iteration-5 #483）。没有标签权限时取不到定义，不显示这个筛选
  const tagCodes = useQuery({
    queryKey: ["tag-definitions"],
    queryFn: () => request<AdminComponents["schemas"]["TagDefinitionItem"][]>("/api/admin/v1/tags/definitions"),
  });
  const refresh = () => qc.invalidateQueries({ queryKey: ["offers"] });
  const rows = useMemo(() => groupByProduct(offers.data?.items ?? []), [offers.data]);
  // 批量上下架与删除（管理后台 #28；变更 iteration-5 #793、#1054）：勾选 → 确认（下架可填原因）→ 逐条结果，失败原因用接口返回的文案
  const [selected, setSelected] = useState<OfferItem[]>([]);
  const [batch, setBatch] = useState<BatchKind>();
  const [offReason, setOffReason] = useState("");
  const [running, setRunning] = useState(false);
  const [batchResult, setBatchResult] = useState<{ kind: BatchKind; succeeded: number; failed: { sku: string; reason: string }[] }>();
  // 换筛选或翻页时清空勾选，避免对看不见的商品操作
  const clearSelection = () => setSelected([]);

  async function runBatch() {
    const kind = batch!;
    const ids = selected.map((o) => o.offerId!);
    setRunning(true);
    try {
      const r =
        kind === "on"
          ? await offerApi.onShelf(ids)
          : kind === "off"
            ? await offerApi.offShelf(ids, offReason.trim() || undefined)
            : await offerApi.delete(ids);
      const sku = new Map(selected.map((o) => [o.offerId!, o.sellerSku ?? o.offerId!]));
      setBatchResult({
        kind,
        succeeded: r.succeeded?.length ?? 0,
        failed: Object.entries(r.failed ?? {}).map(([id, reason]) => ({ sku: sku.get(id) ?? id, reason })),
      });
      setBatch(undefined);
      setOffReason("");
      setSelected([]);
      void refresh();
    } catch (e) {
      fail(e);
    } finally {
      setRunning(false);
    }
  }

  async function shelf(o: OfferItem, on: boolean) {
    try {
      const r = on ? await offerApi.onShelf([o.offerId!]) : await offerApi.offShelf([o.offerId!]);
      const reason = r.failed?.[o.offerId!];
      if (reason) message.warning(t("未能{{value}}：{{reason}}", { value: on ? t("上架") : t("下架"), reason }));
      else message.success(on ? t("已上架") : t("已下架"));
      void refresh();
    } catch (e) {
      fail(e);
    }
  }

  async function remove(o: OfferItem) {
    try {
      const reason = (await offerApi.delete([o.offerId!])).failed?.[o.offerId!];
      if (reason) message.warning(t("未能{{value}}：{{reason}}", { value: t("删除"), reason }));
      else message.success(t("已删除"));
      setSelected((s) => s.filter((x) => x.offerId !== o.offerId));
      void refresh();
    } catch (e) {
      fail(e);
    }
  }

  return (
    <>
      <Card size="small" style={{ marginBottom: 16 }}>
        <Space style={{ width: "100%", justifyContent: "space-between" }} wrap>
          <Space wrap>
            <Select
              allowClear
              placeholder={t("全部状态")}
              aria-label={t("状态筛选")}
              style={{ width: 200 }}
              value={status}
              options={Object.entries(OFFER_STATUS).map(([value, s]) => ({ value, label: s.label }))}
              onChange={(v?: string) => {
                setQ({ status: v, page: undefined });
                clearSelection();
              }}
            />
            {(tagCodes.data ?? []).length > 0 && (
              <Select
                allowClear
                showSearch
                placeholder={t("全部标签")}
                aria-label={t("标签筛选")}
                style={{ width: 200 }}
                value={tag}
                options={(tagCodes.data ?? []).map((d) => ({ value: d.code!, label: d.code! }))}
                onChange={(v?: string) => {
                  setQ({ tag: v, page: undefined });
                  clearSelection();
                }}
              />
            )}
            <Input.Search placeholder={t("SKU 或标题")} aria-label={t("搜索商品")} allowClear defaultValue={keyword} style={{ width: 260 }} onSearch={(v) => { setQ({ keyword: v.trim() || undefined, page: undefined }); clearSelection(); }} />
          </Space>
          <Space wrap>
            <Button disabled={!selected.length} onClick={() => setBatch("on")}>{t("批量上架（{{n}}）", { n: selected.length })}</Button>
            <Button disabled={!selected.length} onClick={() => setBatch("off")}>{t("批量下架（{{n}}）", { n: selected.length })}</Button>
            <Button danger disabled={!selected.length} onClick={() => setBatch("delete")}>{t("批量删除（{{n}}）", { n: selected.length })}</Button>
            <Button type="primary" onClick={() => setCreating(true)}>{t("新建商品")}</Button>
          </Space>
        </Space>
      </Card>
      <Table<OfferRow>
        rowKey={(r) => r.groupKey ?? r.offerId!}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1200, y: "calc(100vh - 450px)" }}
        loading={offers.isPending}
        expandable={{ indentSize: 24 }}
        rowSelection={{
          selectedRowKeys: selected.map((o) => o.offerId!),
          // 勾选分组行等于勾选它的各规格；分组行本身不提交
          onChange: (_, picked) => setSelected(picked.filter((r) => !isGroup(r))),
          // 已封禁的不能上架也不能下架（解封在“商品审核 → 封禁管理”）
          getCheckboxProps: (o) => ({
            disabled: o.status === "BANNED",
            "aria-label": isGroup(o) ? t("选择 {{title}} 的全部规格", { title: o.title ?? "" }) : t("选择 {{sku}}", { sku: o.sellerSku ?? "" }),
          }),
        }}
        dataSource={rows}
        pagination={{
          current: page,
          pageSize: 20,
          total: offers.data?.total,
          onChange: (p) => {
            setQ({ page: pageParam(p) });
            clearSelection();
          },
          showTotal: (n) => t("共 {{n}} 个规格", { n }),
        }}
        columns={[
          {
            title: t("主图"),
            dataIndex: "mainImage",
            width: 64,
            render: (v?: string) => (v ? <img src={v} alt="" width={40} height={40} style={{ objectFit: "cover", borderRadius: 4 }} /> : null),
          },
          {
            title: "SKU",
            dataIndex: "sellerSku",
            width: 220,
            render: (v: string | undefined, r) => (isGroup(r) ? <Tag>{t("{{n}} 个规格", { n: r.variantCount })}</Tag> : v),
          },
          { title: t("标题"), dataIndex: "title", ellipsis: true },
          { title: t("售价"), width: 150, align: "right", render: (_, r) => <span style={{ whiteSpace: "nowrap" }}>{priceText(r)}</span> },
          { title: t("可售库存"), dataIndex: "available", width: 100, align: "right", render: (v?: number) => (v == null ? "—" : Number(v)) },
          { title: t("状态"), width: 90, render: (_, o) => (isGroup(o) ? null : <Tag color={OFFER_STATUS[o.status!]?.color}>{OFFER_STATUS[o.status!]?.label}</Tag>) },
          { title: t("内容审核"), width: 100, render: (_, o) => (isGroup(o) ? null : <Tag color={REVIEW_STATUS[o.contentReviewStatus!]?.color}>{REVIEW_STATUS[o.contentReviewStatus!]?.label}</Tag>) },
          { title: t("自动上架"), width: 90, render: (_, o) => (isGroup(o) ? null : o.publishIntent ? <Tag color="blue">{t("是")}</Tag> : "—") },
          {
            title: t("操作"),
            width: 210,
            fixed: "right",
            render: (_, o) =>
              isGroup(o) ? null : (
                <Space size={0}>
                  <Button size="small" type="link" onClick={() => setEditing(o.offerId)}>{t("编辑")}</Button>
                  {o.status === "ON_SHELF" ? (
                    <Popconfirm
                      title={t("下架 {{sku}}？", { sku: o.sellerSku ?? "" })}
                      description={t("已付款未发货的订单照常履约。")}
                      okText={t("确认下架")}
                      onConfirm={() => shelf(o, false)}
                    >
                      <Button size="small" type="link">{t("下架")}</Button>
                    </Popconfirm>
                  ) : (
                    <Button size="small" type="link" disabled={o.status === "BANNED"} title={o.status === "BANNED" ? t("已封禁的商品须先在“商品审核”解封") : undefined} onClick={() => shelf(o, true)}>{t("上架")}</Button>
                  )}
                  {o.status !== "ON_SHELF" && o.status !== "BANNED" && (
                    <Popconfirm
                      title={t("删除 {{sku}}？", { sku: o.sellerSku ?? "" })}
                      description={t("删除后不能恢复；历史订单照常可查。")}
                      okText={t("确认删除")}
                      okButtonProps={{ danger: true }}
                      onConfirm={() => remove(o)}
                    >
                      <Button size="small" type="link" danger>{t("删除")}</Button>
                    </Popconfirm>
                  )}
                  {o.productId && <Link to={`/prices?offerId=${o.offerId}`}>{t("价格")}</Link>}
                </Space>
              ),
          },
        ]}
      />
      <Modal
        title={batch && BATCH[batch].title(selected.length)}
        open={!!batch}
        okText={batch && BATCH[batch].ok}
        okButtonProps={{ danger: batch === "delete" }}
        confirmLoading={running}
        onOk={runBatch}
        onCancel={() => setBatch(undefined)}
        destroyOnHidden
      >
        <Typography.Paragraph type="secondary">
          {batch && BATCH[batch].hint}
        </Typography.Paragraph>
        <Typography.Paragraph>{selected.map((o) => o.sellerSku).join("、")}</Typography.Paragraph>
        {batch === "off" && (
          <Input.TextArea aria-label={t("下架原因（选填，记入操作日志）")} placeholder={t("下架原因（选填，记入操作日志）")} value={offReason} onChange={(e) => setOffReason(e.target.value)} maxLength={255} />
        )}
      </Modal>
      <Modal
        title={batchResult && BATCH[batchResult.kind].result}
        open={!!batchResult}
        footer={null}
        onCancel={() => setBatchResult(undefined)}
      >
        <Typography.Paragraph>
          {t("成功 {{ok}} 件，失败 {{bad}} 件", { ok: batchResult?.succeeded ?? 0, bad: batchResult?.failed.length ?? 0 })}
        </Typography.Paragraph>
        {!!batchResult?.failed.length && (
          <List
            size="small"
            dataSource={batchResult.failed}
            renderItem={(f) => (
              <List.Item>
                <Typography.Text strong>{f.sku}</Typography.Text>：{f.reason}
              </List.Item>
            )}
          />
        )}
      </Modal>
      {editing && <OfferDrawer offerId={editing} onClose={() => setEditing(undefined)} onSaved={refresh} />}
      {creating && <NewOfferDrawer onClose={() => setCreating(false)} onSaved={refresh} />}
    </>
  );
}
