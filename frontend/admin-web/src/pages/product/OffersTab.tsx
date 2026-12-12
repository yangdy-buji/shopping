import { useQuery, useQueryClient } from "@tanstack/react-query";
import {
  App,
  Card,
  Input,
  List,
  Modal,
  Select,
  Space,
  Table,
  Tag,
  Typography,
} from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { Link } from "react-router";
import { type AdminComponents, request } from "@yuanyuan/api-client";
import { offerApi, type OfferItem } from "../../api";
import { t } from "../../i18n";
import { OFFER_STATUS, REVIEW_STATUS, useFail } from "./offerShared";
import { OfferDrawer, NewOfferDrawer } from "./OfferDrawers";

/** 商品管理“商品”页签（从 OffersPage 拆出）。 */
export function OffersTab() {
  const { message } = App.useApp();
  const fail = useFail();
  const qc = useQueryClient();
  const [status, setStatus] = useState<string>();
  const [keyword, setKeyword] = useState<string>();
  const [tag, setTag] = useState<string>();
  const [page, setPage] = useState(1);
  const [editing, setEditing] = useState<string>();
  const [creating, setCreating] = useState(false);
  const offers = useQuery({ queryKey: ["offers", status, keyword, tag, page], queryFn: () => offerApi.list({ status, keyword, tag, page }) });
  // 按标签筛选（变更 iteration-5 #483）。没有标签权限时取不到定义，不显示这个筛选
  const tagCodes = useQuery({
    queryKey: ["tag-definitions"],
    queryFn: () => request<AdminComponents["schemas"]["TagDefinitionItem"][]>("/api/admin/v1/tags/definitions"),
  });
  const refresh = () => qc.invalidateQueries({ queryKey: ["offers"] });
  // 批量上下架（管理后台 #28；变更 iteration-5 #793）：勾选 → 确认（下架可填原因）→ 逐条结果，失败原因用接口返回的文案
  const [selected, setSelected] = useState<OfferItem[]>([]);
  const [batch, setBatch] = useState<"on" | "off">();
  const [offReason, setOffReason] = useState("");
  const [running, setRunning] = useState(false);
  const [batchResult, setBatchResult] = useState<{ on: boolean; succeeded: number; failed: { sku: string; reason: string }[] }>();
  // 换筛选或翻页时清空勾选，避免对看不见的商品操作
  const clearSelection = () => setSelected([]);

  async function runBatch() {
    const on = batch === "on";
    const ids = selected.map((o) => o.offerId!);
    setRunning(true);
    try {
      const r = on ? await offerApi.onShelf(ids) : await offerApi.offShelf(ids, offReason.trim() || undefined);
      const sku = new Map(selected.map((o) => [o.offerId!, o.sellerSku ?? o.offerId!]));
      setBatchResult({
        on,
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
              options={Object.entries(OFFER_STATUS).map(([value, s]) => ({ value, label: s.label }))}
              onChange={(v?: string) => {
                setStatus(v);
                setPage(1);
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
                options={(tagCodes.data ?? []).map((d) => ({ value: d.code!, label: d.code! }))}
                onChange={(v?: string) => {
                  setTag(v);
                  setPage(1);
                  clearSelection();
                }}
              />
            )}
            <Input.Search placeholder={t("SKU 或标题")} aria-label={t("搜索商品")} allowClear style={{ width: 260 }} onSearch={(v) => { setKeyword(v || undefined); setPage(1); clearSelection(); }} />
          </Space>
          <Space wrap>
            <Button disabled={!selected.length} onClick={() => setBatch("on")}>{t("批量上架（{{n}}）", { n: selected.length })}</Button>
            <Button disabled={!selected.length} onClick={() => setBatch("off")}>{t("批量下架（{{n}}）", { n: selected.length })}</Button>
            <Button type="primary" onClick={() => setCreating(true)}>{t("新建商品")}</Button>
          </Space>
        </Space>
      </Card>
      <Table<OfferItem>
        rowKey="offerId"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: 1000, y: "calc(100vh - 450px)" }}
        loading={offers.isPending}
        rowSelection={{
          selectedRowKeys: selected.map((o) => o.offerId!),
          onChange: (_, rows) => setSelected(rows),
          // 已封禁的不能上架也不能下架（解封在“商品审核 → 封禁管理”）
          getCheckboxProps: (o) => ({ disabled: o.status === "BANNED", "aria-label": t("选择 {{sku}}", { sku: o.sellerSku ?? "" }) }),
        }}
        dataSource={offers.data?.items}
        pagination={{
          current: page,
          pageSize: 20,
          total: offers.data?.total,
          onChange: (p) => {
            setPage(p);
            clearSelection();
          },
          showTotal: (n) => t("共 {{n}} 条", { n }),
        }}
        columns={[
          { title: "SKU", dataIndex: "sellerSku", width: 220 },
          { title: t("标题"), dataIndex: "title", ellipsis: true },
          { title: t("状态"), width: 90, render: (_, o) => <Tag color={OFFER_STATUS[o.status!]?.color}>{OFFER_STATUS[o.status!]?.label}</Tag> },
          { title: t("内容审核"), width: 100, render: (_, o) => <Tag color={REVIEW_STATUS[o.contentReviewStatus!]?.color}>{REVIEW_STATUS[o.contentReviewStatus!]?.label}</Tag> },
          { title: t("自动上架"), width: 90, render: (_, o) => (o.publishIntent ? <Tag color="blue">{t("是")}</Tag> : "—") },
          {
            title: t("操作"),
            width: 170,
            fixed: "right",
            render: (_, o) => (
              <Space size={0}>
                <Button size="small" type="link" onClick={() => setEditing(o.offerId)}>{t("编辑")}</Button>
                {o.status === "ON_SHELF" ? (
                  <Button size="small" type="link" onClick={() => shelf(o, false)}>{t("下架")}</Button>
                ) : (
                  <Button size="small" type="link" disabled={o.status === "BANNED"} title={o.status === "BANNED" ? t("已封禁的商品须先在“商品审核”解封") : undefined} onClick={() => shelf(o, true)}>{t("上架")}</Button>
                )}
                {o.productId && <Link to={`/prices?offerId=${o.offerId}`}>{t("价格")}</Link>}
              </Space>
            ),
          },
        ]}
      />
      <Modal
        title={batch === "on" ? t("批量上架 {{n}} 件商品", { n: selected.length }) : t("批量下架 {{n}} 件商品", { n: selected.length })}
        open={!!batch}
        okText={batch === "on" ? t("确认上架") : t("确认下架")}
        confirmLoading={running}
        onOk={runBatch}
        onCancel={() => setBatch(undefined)}
        destroyOnHidden
      >
        <Typography.Paragraph type="secondary">
          {batch === "on"
            ? t("逐件按上架条件判定（内容审核、售价、库存等），不满足的不上架并给出原因。")
            : t("已付款未发货的订单照常履约；不在售的商品会给出失败原因。")}
        </Typography.Paragraph>
        <Typography.Paragraph>{selected.map((o) => o.sellerSku).join("、")}</Typography.Paragraph>
        {batch === "off" && (
          <Input.TextArea aria-label={t("下架原因（选填，记入操作日志）")} placeholder={t("下架原因（选填，记入操作日志）")} value={offReason} onChange={(e) => setOffReason(e.target.value)} maxLength={255} />
        )}
      </Modal>
      <Modal
        title={batchResult?.on ? t("批量上架结果") : t("批量下架结果")}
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
