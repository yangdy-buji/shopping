import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage, randomUuid } from "@yuanyuan/api-client";
import { useStaffSession } from "../../session";
import {
  Alert,
  App,
  Button,
  Card,
  Checkbox,
  DatePicker,
  Drawer,
  Form,
  Input,
  InputNumber,
  List,
  Modal,
  Select,
  Space,
  Table,
  Tabs,
  Tag,
  TreeSelect,
  Typography,
} from "antd";
import { useState } from "react";
import { Link } from "react-router";
import { type AdminComponents, request } from "@yuanyuan/api-client";
import { VirtualConfigFields, fromFulfillmentConfig, toFulfillmentConfig, type VirtualConfigValues } from "./VirtualConfigFields";
import {
  catalogApi,
  libraryApi,
  offerApi,
  type MatchItem,
  type OfferDetail,
  type OfferItem,
  type SaveOfferRequest,
  type WarrantyItem,
} from "../../api";
import { leafTreeData } from "./CategoriesPage";
import { LibraryTab } from "./LibraryTab";
import { ImageInput } from "./ImageInput";
import { ProductFields, toProductPayload, type ProductFormValues } from "./ProductForm";
import { PurchaseLimitPanel } from "../trade/PurchaseLimitPanel";
import { t } from "../../i18n";

export const OFFER_STATUS: Record<string, { color?: string; label: string }> = {
  DRAFT: { label: t("草稿") },
  ON_SHELF: { color: "green", label: t("在售") },
  OFF_SHELF: { color: "default", label: t("已下架") },
  BANNED: { color: "red", label: t("已封禁") },
};

export const REVIEW_STATUS: Record<string, { color?: string; label: string }> = {
  PENDING: { color: "orange", label: t("待审核") },
  APPROVED: { color: "green", label: t("已通过") },
  REJECTED: { color: "red", label: t("已驳回") },
};

function useFail() {
  const { message } = App.useApp();
  return (e: unknown) => void message.error(errorMessage(e, t("操作失败")));
}

/** 商品管理（管理后台 #28 商品列表、#29 商品编辑、#18 产品库）：价格在“价格管理”页编辑。 */
export function OffersPage() {
  return (
    <Card title={t("商品管理")}>
      <Tabs
        items={[
          { key: "offers", label: t("商品"), children: <OffersTab /> },
          { key: "library", label: t("产品库"), children: <LibraryTab /> },
          { key: "terms", label: t("保修与品牌授权"), children: <TermsTab /> },
        ]}
      />
    </Card>
  );
}

function OffersTab() {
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

type OfferFormValues = VirtualConfigValues & {
  sellerSku: string;
  fulfillmentType: string;
  deliveryModes?: string[];
  handlingDays?: number;
  warrantyTermsId?: string;
  returnable: boolean;
  returnDays?: number;
  buyerPaysReturnShipping?: boolean;
  giftOnly?: boolean;
  titleSuffix?: string;
  publishIntent?: boolean;
  publishNow?: boolean;
};

function toOfferRequest(v: OfferFormValues, extra: Partial<SaveOfferRequest>): SaveOfferRequest {
  return {
    sellerSku: v.sellerSku,
    fulfillmentType: v.fulfillmentType,
    deliveryModes: v.deliveryModes?.length ? v.deliveryModes : undefined,
    handlingDays: v.handlingDays,
    warrantyTermsId: v.warrantyTermsId,
    returnPolicy: { returnable: v.returnable, returnDays: v.returnable ? (v.returnDays ?? 30) : 0, buyerPaysReturnShipping: !!v.buyerPaysReturnShipping, policyVersion: "form" },
    giftOnly: !!v.giftOnly,
    titleSuffix: v.titleSuffix,
    publishIntent: !!v.publishIntent,
    publishNow: !!v.publishNow,
    fulfillmentConfig: toFulfillmentConfig(v.fulfillmentType, v),
    ...extra,
  };
}

/** offer 经营信息表单（新建与编辑共用）。 */
function OfferFields({ bound, warranties }: { bound: boolean; warranties: WarrantyItem[] }) {
  return (
    <>
      <Form.Item label={t("商家 SKU")} name="sellerSku" rules={[{ required: true }]}>
        <Input />
      </Form.Item>
      <Form.Item label={t("履约类型")} name="fulfillmentType" rules={[{ required: true }]}>
        <Select aria-label={t("履约类型")} options={[{ value: "PHYSICAL", label: t("实物配送") }, { value: "VOUCHER", label: t("服务券") }, { value: "CREDENTIAL", label: t("数字凭证") }]} />
      </Form.Item>
      <VirtualConfigFields />
      <Form.Item label={t("配送方（为空按平台配送）")} name="deliveryModes">
        <Checkbox.Group options={[{ value: "PLATFORM", label: t("平台配送") }, { value: "SELLER", label: t("商家配送") }]} />
      </Form.Item>
      <Form.Item label={t("备货天数（商家配送必填）")} name="handlingDays">
        <InputNumber min={0} max={30} />
      </Form.Item>
      <Form.Item label={t("保修条款")} name="warrantyTermsId">
        <Select allowClear aria-label={t("保修条款")} options={warranties.map((w) => ({ value: w.termsId!, label: t("{{name}}（{{durationDays}} 天）", { name: w.name, durationDays: w.durationDays }) }))} />
      </Form.Item>
      <Space>
        <Form.Item name="returnable" valuePropName="checked">
          <Checkbox>{t("可退货")}</Checkbox>
        </Form.Item>
        <Form.Item label={t("退货天数")} name="returnDays">
          <InputNumber min={0} max={365} />
        </Form.Item>
        <Form.Item name="buyerPaysReturnShipping" valuePropName="checked">
          <Checkbox>{t("买家承担退货运费")}</Checkbox>
        </Form.Item>
      </Space>
      <Form.Item label={t("附加说明")} name="titleSuffix">
        <Input />
      </Form.Item>
      <Form.Item name="giftOnly" valuePropName="checked">
        <Checkbox>{t("仅作赠品（不单独售卖、不进搜索）")}</Checkbox>
      </Form.Item>
      <Form.Item name="publishIntent" valuePropName="checked">
        <Checkbox>{t("条件满足后自动上架（审核通过、设价、入库后）")}</Checkbox>
      </Form.Item>
      {bound && (
        <Form.Item name="publishNow" valuePropName="checked">
          <Checkbox>{t("保存后立即上架")}</Checkbox>
        </Form.Item>
      )}
    </>
  );
}

function Blockers({ offer }: { offer: OfferDetail }) {
  if (!offer.blockers?.length) {
    return offer.status === "ON_SHELF" ? <Alert type="success" showIcon message={t("在售中")} /> : <Alert type="success" showIcon message={t("上架前置条件已满足，可以上架")} />;
  }
  return (
    <Alert
      type="warning"
      showIcon
      message={t("暂不能上架")}
      description={
        <ul style={{ margin: 0, paddingLeft: 16 }}>
          {offer.blockers.map((b) => (
            <li key={`${b.code}-${b.field}`}>
              {b.message}（{b.code}
              {b.field ? ` · ${b.field}` : ""}）
            </li>
          ))}
        </ul>
      }
    />
  );
}

/**
 * 能力设置（变更 iteration-5 #338）：不可搜索、隐藏价格。按 version 条件更新、记审计；只有 product:offer:capability 能改。
 * 标签与扩展属性（#22）推后，这里是最小入口。
 */
function Capabilities({ offer, onSaved }: { offer: OfferDetail; onSaved: () => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const session = useStaffSession();
  const perms = new Set(session.data?.permissions ?? []);
  if (!perms.has("*") && !perms.has("product:offer:capability")) return null;
  const save = async (notSearchable: boolean, priceHidden: boolean) => {
    try {
      await offerApi.updateCapabilities(offer.offerId!, { notSearchable, priceHidden, expectedVersion: offer.version! });
      message.success(t("已保存"));
      void qc.invalidateQueries({ queryKey: ["offer", offer.offerId] });
      onSaved();
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    }
  };
  return (
    <Space wrap>
      <Checkbox checked={!!offer.notSearchable} onChange={(e) => void save(e.target.checked, !!offer.priceHidden)}>
        {t("不可搜索")}</Checkbox>
      <Checkbox checked={!!offer.priceHidden} onChange={(e) => void save(!!offer.notSearchable, e.target.checked)}>
        {t("隐藏价格")}</Checkbox>
    </Space>
  );
}

function OfferDrawer({ offerId, onClose, onSaved }: { offerId: string; onClose: () => void; onSaved: () => void }) {
  const { message } = App.useApp();
  const fail = useFail();
  const offer = useQuery({ queryKey: ["offer", offerId], queryFn: () => offerApi.get(offerId) });
  const warranties = useQuery({ queryKey: ["warranties"], queryFn: offerApi.warranties });
  const o = offer.data;

  return (
    <Drawer title={o ? t("编辑商品：{{sellerSku}}", { sellerSku: o.sellerSku }) : t("编辑商品")} open onClose={onClose} size="large" destroyOnHidden>
      {o && (
        <>
          <Space direction="vertical" style={{ width: "100%", marginBottom: 16 }}>
            <Typography.Text>
              {o.product ? o.product.title : t("新产品审核中")} <Tag color={OFFER_STATUS[o.status!]?.color}>{OFFER_STATUS[o.status!]?.label}</Tag>
              <Tag color={REVIEW_STATUS[o.contentReviewStatus!]?.color}>{t("内容")}{REVIEW_STATUS[o.contentReviewStatus!]?.label}</Tag>
            </Typography.Text>
            {o.banReason && <Alert type="error" message={t("封禁原因：{{banReason}}", { banReason: o.banReason })} />}
            <Blockers offer={o} />
            <Capabilities offer={o} onSaved={onSaved} />
          </Space>
          <Form<OfferFormValues>
          name="offers-1"
            layout="vertical"
            initialValues={{
              sellerSku: o.sellerSku,
              fulfillmentType: o.fulfillmentType,
              deliveryModes: o.deliveryModes,
              handlingDays: o.handlingDays,
              warrantyTermsId: o.warrantyTermsId,
              returnable: o.returnPolicy?.returnable ?? true,
              returnDays: o.returnPolicy?.returnDays,
              buyerPaysReturnShipping: o.returnPolicy?.buyerPaysReturnShipping,
              giftOnly: o.giftOnly,
              titleSuffix: o.titleSuffix,
              publishIntent: o.publishIntent,
              ...fromFulfillmentConfig(o.fulfillmentConfig as Record<string, unknown> | undefined),
            }}
            onFinish={async (v) => {
              try {
                const r = await offerApi.update(offerId, toOfferRequest(v, { version: o.version }));
                r.issues?.forEach((i) => void message.warning(i.message));
                message.success(r.onShelf ? t("已保存并上架") : t("已保存"));
                onSaved();
                void offer.refetch();
              } catch (e) {
                fail(e);
              }
            }}
          >
            <OfferFields bound={!!o.productId} warranties={warranties.data ?? []} />
            <Button type="primary" htmlType="submit">{t("保存")}</Button>
          </Form>
          <PurchaseLimitPanel offerId={offerId} />
        </>
      )}
    </Drawer>
  );
}

/** 新建商品：先匹配产品库（GTIN / 品牌 + 型号 / 关键词），命中则只填经营信息；未命中提交新产品，待审核期间以草稿保存。 */
function NewOfferDrawer({ onClose, onSaved }: { onClose: () => void; onSaved: () => void }) {
  const { message } = App.useApp();
  const fail = useFail();
  const [matches, setMatches] = useState<MatchItem[]>();
  const [target, setTarget] = useState<{ productId?: string; submissionId?: string; title: string }>();
  const [submitting, setSubmitting] = useState(false);
  const warranties = useQuery({ queryKey: ["warranties"], queryFn: offerApi.warranties });

  return (
    <Drawer title={t("新建商品")} open onClose={onClose} size="large" destroyOnHidden>
      {!target && !submitting && (
        <>
          <Form
          name="offers-2"
            layout="inline"
            style={{ marginBottom: 16 }}
            onFinish={async (v: { gtin?: string; keyword?: string }) => {
              try {
                setMatches(await libraryApi.match({ gtin: v.gtin || undefined, keyword: v.keyword || undefined }));
              } catch (e) {
                fail(e);
              }
            }}
          >
            <Form.Item name="gtin">
              <Input placeholder="GTIN / UPC" aria-label="GTIN" />
            </Form.Item>
            <Form.Item name="keyword">
              <Input placeholder={t("型号或关键词")} aria-label={t("关键词")} />
            </Form.Item>
            <Button htmlType="submit">{t("匹配产品库")}</Button>
          </Form>
          {matches && (
            <List
              bordered
              dataSource={matches}
              locale={{ emptyText: t("产品库中没有匹配的产品") }}
              renderItem={(m) => (
                <List.Item
                  actions={[
                    <Button key="pick" size="small" disabled={m.alreadyHasMyOffer || m.status !== "ACTIVE"} onClick={() => setTarget({ productId: m.productId, title: m.title! })}>
                      {m.alreadyHasMyOffer ? t("已有商品") : t("选择")}
                    </Button>,
                  ]}
                >
                  {m.title} <Tag>{m.matchedBy}</Tag>
                  <Typography.Text type="secondary">{t("匹配度")}{" "}{m.score}</Typography.Text>
                </List.Item>
              )}
            />
          )}
          <Button style={{ marginTop: 16 }} onClick={() => setSubmitting(true)}>
            {t("未命中：提交新产品")}</Button>
        </>
      )}
      {submitting && !target && (
        <SubmitProductForm
          onSubmitted={(submissionId, title) => {
            setSubmitting(false);
            setTarget({ submissionId, title });
          }}
        />
      )}
      {target && (
        <>
          <Alert style={{ marginBottom: 16 }} type="info" message={target.productId ? t("产品：{{title}}", { title: target.title }) : t("新产品待审核：{{title}}（审核通过后才能设价与入库）", { title: target.title })} />
          <Form<OfferFormValues>
          name="offers-3"
            layout="vertical"
            initialValues={{
              fulfillmentType: "PHYSICAL",
              returnable: true,
              returnDays: 30,
              publishIntent: !target.productId,
              ...fromFulfillmentConfig(undefined),
            }}
            onFinish={async (v) => {
              try {
                const r = await offerApi.create(
                  toOfferRequest(v, { productId: target.productId, submissionId: target.submissionId, requestId: randomUuid() }),
                );
                r.issues?.forEach((i) => void message.warning(i.message));
                message.success(t("已创建"));
                onSaved();
                onClose();
              } catch (e) {
                fail(e);
              }
            }}
          >
            <OfferFields bound={!!target.productId} warranties={warranties.data ?? []} />
            <Button type="primary" htmlType="submit">{t("创建")}</Button>
          </Form>
        </>
      )}
    </Drawer>
  );
}

function SubmitProductForm({ onSubmitted }: { onSubmitted: (submissionId: string, title: string) => void }) {
  const fail = useFail();
  const categories = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories });
  const brands = useQuery({ queryKey: ["catalog-brands"], queryFn: catalogApi.brands });
  const [form] = Form.useForm();
  const categoryId = Form.useWatch("categoryId", form) as string | undefined;

  return (
    <Form
          name="offers-4"
      form={form}
      layout="vertical"
      onFinish={async (v: ProductFormValues & { categoryId: string; brandId?: string; familyName: string; evidence?: string }) => {
        try {
          const template = (await catalogApi.template(v.categoryId)).attributes;
          const r = await libraryApi.submit({
            requestId: randomUuid(),
            categoryId: v.categoryId,
            brandId: v.brandId,
            familyName: v.familyName,
            variants: [{ ...toProductPayload(v, template), type: "GOODS" }],
            evidenceUrls: v.evidence ? [v.evidence] : [],
          });
          onSubmitted(r.id!, v.familyName);
        } catch (e) {
          fail(e);
        }
      }}
    >
      <Form.Item label={t("类目")} name="categoryId" rules={[{ required: true }]}>
        <TreeSelect treeDefaultExpandAll treeData={leafTreeData(categories.data)} aria-label={t("类目")} />
      </Form.Item>
      <Form.Item label={t("品牌")} name="brandId">
        <Select allowClear aria-label={t("品牌")} options={(brands.data ?? []).map((b) => ({ value: b.brandId!, label: b.name }))} />
      </Form.Item>
      <Form.Item label={t("款名")} name="familyName" rules={[{ required: true }]}>
        <Input />
      </Form.Item>
      <ProductFields categoryId={categoryId} />
      <Form.Item label={t("依据（品牌官网或包装照片链接）")} name="evidence">
        <Input />
      </Form.Item>
      <Button type="primary" htmlType="submit">{t("提交审核")}</Button>
    </Form>
  );
}

function TermsTab() {
  const { message } = App.useApp();
  const fail = useFail();
  const qc = useQueryClient();
  const warranties = useQuery({ queryKey: ["warranties"], queryFn: offerApi.warranties });
  const brands = useQuery({ queryKey: ["catalog-brands"], queryFn: catalogApi.brands });

  return (
    <Space direction="vertical" style={{ width: "100%" }} size="large">
      <Card size="small" title={t("店铺保修条款（购买前公示）")}>
        <Table<WarrantyItem>
          rowKey="termsId"
          size="small"
          pagination={false}
          dataSource={warranties.data}
          columns={[
            { title: t("名称"), dataIndex: "name" },
            { title: t("天数"), dataIndex: "durationDays" },
            { title: t("版本"), dataIndex: "version" },
          ]}
        />
        <Form
          name="offers-5"
          layout="inline"
          style={{ marginTop: 12 }}
          onFinish={async (v: { name: string; durationDays: number; coverage: string }) => {
            try {
              await offerApi.createWarranty({ ...v, enabled: true });
              message.success(t("已保存"));
              void qc.invalidateQueries({ queryKey: ["warranties"] });
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item name="name" rules={[{ required: true }]}>
            <Input placeholder={t("名称")} aria-label={t("保修名称")} />
          </Form.Item>
          <Form.Item name="durationDays" rules={[{ required: true }]}>
            <InputNumber min={1} placeholder={t("天数")} aria-label={t("保修天数")} />
          </Form.Item>
          <Form.Item name="coverage" rules={[{ required: true }]}>
            <Input placeholder={t("保修范围与排除项")} aria-label={t("保修范围")} />
          </Form.Item>
          <Button htmlType="submit">{t("新增条款")}</Button>
        </Form>
      </Card>
      <Card size="small" title={t("提交品牌授权（审核通过后，命中产品库的该品牌商品走快速通道）")}>
        <Form
          name="offers-6"
          layout="vertical"
          onFinish={async (v: { brandId: string; authType: string; evidence: string; validTo?: { format: (f: string) => string } }) => {
            try {
              await offerApi.submitBrandAuth({ brandId: v.brandId, authType: v.authType, evidence: [v.evidence], validTo: v.validTo?.format("YYYY-MM-DD") });
              message.success(t("已提交，等待审核"));
            } catch (e) {
              fail(e);
            }
          }}
        >
          <Form.Item label={t("品牌")} name="brandId" rules={[{ required: true }]}>
            <Select aria-label={t("授权品牌")} options={(brands.data ?? []).map((b) => ({ value: b.brandId!, label: b.name }))} />
          </Form.Item>
          <Form.Item label={t("授权类型")} name="authType" rules={[{ required: true }]}>
            <Select
              aria-label={t("授权类型")}
              options={[{ value: "BRAND_OWNER", label: t("品牌方") }, { value: "AUTHORIZED_DEALER", label: t("授权经销商") }, { value: "INVOICE", label: t("进货凭证") }]}
            />
          </Form.Item>
          <Form.Item label={t("授权文件")} name="evidence" rules={[{ required: true }]}>
            <ImageInput />
          </Form.Item>
          <Form.Item label={t("有效期至")} name="validTo">
            <DatePicker />
          </Form.Item>
          <Button type="primary" htmlType="submit">{t("提交")}</Button>
        </Form>
      </Card>
    </Space>
  );
}
