import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage, randomUuid } from "@yuanyuan/api-client";
import { useStaffSession } from "../../session";
import {
  Alert,
  App,
  Checkbox,
  Drawer,
  Input,
  InputNumber,
  List,
  Radio,
  Select,
  Space,
  Tag,
  TreeSelect,
  Typography,
} from "antd";
import { Button, Form } from "../../ui/async";
import { useState } from "react";
import { Link } from "react-router";
import {
  VirtualConfigFields,
  fromFulfillmentConfig,
  toFulfillmentConfig,
  type VirtualConfigValues,
} from "./VirtualConfigFields";
import {
  catalogApi,
  libraryApi,
  offerApi,
  type MatchItem,
  type OfferDetail,
  type SaveOfferRequest,
  type WarrantyItem,
} from "../../api";
import { leafTreeData } from "./CategoriesPage";
import { ProductFields, toProductPayload, type ProductFormValues } from "./ProductForm";
import { PurchaseLimitPanel } from "../trade/PurchaseLimitPanel";
import { t } from "../../i18n";
import { DEFAULT_QUALITY_HOURS, OFFER_STATUS, REVIEW_STATUS, useFail } from "./offerShared";
import { useChinaSite } from "../../site";
import { useCloseGuard } from "../../ui/useCloseGuard";

/** 商品编辑与新建抽屉、提交产品表单（从 OffersPage 拆出）。 */
export type OfferFormValues = VirtualConfigValues & {
  sellerSku: string;
  fulfillmentType: string;
  deliveryModes?: string[];
  handlingDays?: number;
  warrantyTermsId?: string;
  returnable: boolean;
  returnDays?: number;
  buyerPaysReturnShipping?: boolean;
  qualityHours?: number | null;
  exemptReason?: ExemptReason | null;
  giftOnly?: boolean;
  titleSuffix?: string;
  publishIntent?: boolean;
  publishNow?: boolean;
};

type ExemptReason = NonNullable<NonNullable<SaveOfferRequest["returnPolicy"]>["exemptReason"]>;

/** 只有生鲜（美国站不显示理由，按有没有填时限）才带质量问题时限。 */
function returnPolicyOf(v: OfferFormValues): SaveOfferRequest["returnPolicy"] {
  const base = { buyerPaysReturnShipping: !!v.buyerPaysReturnShipping, policyVersion: "form" };
  if (v.returnable) return { returnable: true, returnDays: v.returnDays ?? 30, ...base };
  const reason = v.exemptReason ?? undefined;
  return { returnable: false, returnDays: 0, ...base, exemptReason: reason, qualityHours: !reason || reason === "PERISHABLE" ? (v.qualityHours ?? undefined) : undefined };
}

export function toOfferRequest(v: OfferFormValues, extra: Partial<SaveOfferRequest>): SaveOfferRequest {
  return {
    sellerSku: v.sellerSku,
    fulfillmentType: v.fulfillmentType,
    deliveryModes: v.deliveryModes?.length ? v.deliveryModes : undefined,
    handlingDays: v.handlingDays,
    warrantyTermsId: v.warrantyTermsId,
    returnPolicy: returnPolicyOf(v),
    giftOnly: !!v.giftOnly,
    titleSuffix: v.titleSuffix,
    publishIntent: !!v.publishIntent,
    publishNow: !!v.publishNow,
    fulfillmentConfig: toFulfillmentConfig(v.fulfillmentType, v),
    ...extra,
  };
}

/** 中国站：是否支持七天无理由由发品人按商品选，不预选；不支持只能选法定理由（cn-#167，与后端 ReturnExemptReason 一致）。 */
function ChinaReturnFields() {
  return (
    <>
      <Form.Item label={t("7 天无理由退货")} name="returnable" rules={[{ required: true, message: t("请选择是否支持 7 天无理由退货") }]} extra={t("商品页和结算页按这里显示。网购商品依法应当支持，只有下列几类可以不支持")}>
        <Radio.Group options={[{ value: true, label: t("支持") }, { value: false, label: t("不支持") }]} />
      </Form.Item>
      <Form.Item noStyle dependencies={["returnable", "exemptReason", "fulfillmentType"]}>
        {({ getFieldValue }) => {
          const returnable = getFieldValue("returnable") as boolean | undefined;
          if (returnable === undefined) return null;
          if (returnable)
            return (
              <>
                <Form.Item label={t("退货天数")} name="returnDays" rules={[{ required: true }]} extra={t("从签收次日起算，不少于 7 天")}>
                  <InputNumber min={7} max={365} precision={0} />
                </Form.Item>
                <Form.Item name="buyerPaysReturnShipping" valuePropName="checked">
                  <Checkbox>{t("买家承担退货运费")}</Checkbox>
                </Form.Item>
              </>
            );
          return (
            <>
              <Form.Item label={t("不支持的理由")} name="exemptReason" rules={[{ required: getFieldValue("fulfillmentType") === "PHYSICAL" }]} extra={t("商品有质量问题时，买家仍可申请售后")}>
                <Select
                  aria-label={t("不支持的理由")}
                  options={[
                    { value: "CUSTOM_MADE", label: t("定制商品（按买家要求制作，如刻字、定做尺寸）") },
                    { value: "PERISHABLE", label: t("鲜活易腐商品（如果蔬、鲜花）") },
                    { value: "DIGITAL", label: t("数字化商品（在线下载，或已拆封的音像制品、软件）") },
                    { value: "PERIODICAL", label: t("报纸、期刊") },
                  ]}
                />
              </Form.Item>
              {getFieldValue("exemptReason") === "PERISHABLE" && (
                <Form.Item label={t("质量问题申请时限（小时）")} name="qualityHours" rules={[{ required: true }]} extra={t("一般填 {{hours}}。签收或自提后在这个时限内可凭照片申请仅退款，不用寄回", { hours: DEFAULT_QUALITY_HOURS })}>
                  <InputNumber min={1} max={720} precision={0} />
                </Form.Item>
              )}
            </>
          );
        }}
      </Form.Item>
    </>
  );
}

/** offer 经营信息表单（新建与编辑共用）。 */
export function OfferFields({ bound, warranties }: { bound: boolean; warranties: WarrantyItem[] }) {
  const chinaSite = useChinaSite();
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
      {chinaSite ? (
        <ChinaReturnFields />
      ) : (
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
      )}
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

export function Blockers({ offer }: { offer: OfferDetail }) {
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
/** 改价、看库存的入口（价格与库存在各自页面维护；后台验收 2026-12-18 D4），按权限显示。 */
export function OfferShortcuts({ offerId }: { offerId: string }) {
  const session = useStaffSession();
  const perms = new Set(session.data?.permissions ?? []);
  const can = (p: string) => perms.has("*") || perms.has(p);
  if (!can("product:price") && !can("inventory:adjust")) return null;
  return (
    <Space size="middle">
      {can("product:price") && <Link to={`/prices?offerId=${offerId}`}>{t("改价格")}</Link>}
      {can("inventory:adjust") && <Link to={`/inventory?keyword=${offerId}`}>{t("看库存")}</Link>}
    </Space>
  );
}

export function Capabilities({ offer, onSaved }: { offer: OfferDetail; onSaved: () => void }) {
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

export function OfferDrawer({ offerId, onClose, onSaved }: { offerId: string; onClose: () => void; onSaved: () => void }) {
  const { message } = App.useApp();
  const chinaSite = useChinaSite();
  const fail = useFail();
  const offer = useQuery({ queryKey: ["offer", offerId], queryFn: () => offerApi.get(offerId) });
  const warranties = useQuery({ queryKey: ["warranties"], queryFn: offerApi.warranties });
  const o = offer.data;
  // 改过表单没保存就关抽屉（右上角、遮罩、Esc）先确认（外部 review 2026-12-19）；保存成功后清掉
  const [dirty, setDirty] = useState(false);
  const close = useCloseGuard(dirty, onClose);

  return (
    <Drawer title={o ? t("编辑商品：{{sellerSku}}", { sellerSku: o.sellerSku }) : t("编辑商品")} open onClose={close} size="large" destroyOnHidden>
      {o && (
        <>
          <Space direction="vertical" style={{ width: "100%", marginBottom: 16 }}>
            <Typography.Text>
              {o.product ? o.product.title : t("新产品审核中")} <Tag color={OFFER_STATUS[o.status!]?.color}>{OFFER_STATUS[o.status!]?.label}</Tag>
              <Tag color={REVIEW_STATUS[o.contentReviewStatus!]?.color}>{t("内容")}{REVIEW_STATUS[o.contentReviewStatus!]?.label}</Tag>
            </Typography.Text>
            <OfferShortcuts offerId={o.offerId!} />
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
              returnDays: o.returnPolicy?.returnDays || (chinaSite ? 7 : o.returnPolicy?.returnDays),
              buyerPaysReturnShipping: o.returnPolicy?.buyerPaysReturnShipping,
              qualityHours: o.returnPolicy?.qualityHours ?? (chinaSite ? DEFAULT_QUALITY_HOURS : undefined),
              exemptReason: o.returnPolicy?.exemptReason ?? (o.returnPolicy?.qualityHours ? "PERISHABLE" : undefined),
              giftOnly: o.giftOnly,
              titleSuffix: o.titleSuffix,
              publishIntent: o.publishIntent,
              ...fromFulfillmentConfig(o.fulfillmentConfig as Record<string, unknown> | undefined),
            }}
            onValuesChange={() => setDirty(true)}
            onFinish={async (v) => {
              try {
                const r = await offerApi.update(offerId, toOfferRequest(v, { version: o.version }));
                r.issues?.forEach((i) => void message.warning(i.message));
                message.success(r.onShelf ? t("已保存并上架") : t("已保存"));
                setDirty(false);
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
export function NewOfferDrawer({ onClose, onSaved }: { onClose: () => void; onSaved: () => void }) {
  const chinaSite = useChinaSite();
  const { message } = App.useApp();
  const fail = useFail();
  const [matches, setMatches] = useState<MatchItem[]>();
  const [target, setTarget] = useState<{ productId?: string; submissionId?: string; title: string }>();
  const [submitting, setSubmitting] = useState(false);
  const warranties = useQuery({ queryKey: ["warranties"], queryFn: offerApi.warranties });
  // 关闭保护：填过新产品或经营信息表单、或新产品已提交但商品还没创建时，关闭先确认（匹配产品库的搜索框不算）
  const [dirty, setDirty] = useState(false);
  const close = useCloseGuard(dirty || !!target?.submissionId, onClose);

  return (
    <Drawer title={t("新建商品")} open onClose={close} size="large" destroyOnHidden>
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
          onDirty={() => setDirty(true)}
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
              // 中国站不预选，发品人必须自己选（cn-#167）
              ...(chinaSite ? { returnDays: 7, buyerPaysReturnShipping: true, qualityHours: DEFAULT_QUALITY_HOURS } : { returnable: true, returnDays: 30 }),
              publishIntent: !target.productId,
              ...fromFulfillmentConfig(undefined),
            }}
            onValuesChange={() => setDirty(true)}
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

export function SubmitProductForm({ onSubmitted, onDirty }: { onSubmitted: (submissionId: string, title: string) => void; onDirty?: () => void }) {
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
      onValuesChange={onDirty}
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
