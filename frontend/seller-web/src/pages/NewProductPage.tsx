import { useQuery } from "@tanstack/react-query";
import { newIdempotencyKey } from "@yuanyuan/api-client";
import { Alert, Card, Col, Empty, Flex, Input, Row, Select, Table, TreeSelect } from "antd";
import { useRef, useState } from "react";
import { Link, useNavigate } from "react-router";
import { sellerApi, type S } from "../api";
import { t } from "../i18n";
import { useChinaSite } from "../session";
import { Button, Form, Modal } from "../ui/async";
import { PageTitle, required, requiredValue, Thumb, useSubmit } from "../ui/common";
import { ImageUpload } from "../ui/ImageUpload";
import { cleanTerms, defaultTerms, TermsFields, type Terms } from "../ui/TermsFields";

type Match = S["SellerProductMatchJson"];
type Attr = S["SellerAttrJson"];
type Category = S["SellerCategoryJson"];
type Option = S["SellerVariantOptionJson"];

/** 发布商品：先在产品库里找同款，找到直接卖；没有再填新产品。 */
export function NewProductPage() {
  const shipping = useQuery({ queryKey: ["shipping"], queryFn: sellerApi.shipping });
  const [keyword, setKeyword] = useState("");
  const [selling, setSelling] = useState<Match>();
  const [creating, setCreating] = useState(false);
  const china = useChinaSite();
  const gtin = /^\d{8,14}$/.test(keyword) ? keyword : undefined;
  const q = useQuery({
    queryKey: ["match", keyword],
    queryFn: () => sellerApi.match(gtin ? { gtin } : { keyword }),
    enabled: !!keyword,
  });
  if (shipping.data && !(shipping.data.shipFrom && shipping.data.freight)) {
    return (
      <>
        <PageTitle>{t("发布商品")}</PageTitle>
        <Alert type="warning" showIcon title={t("先设置发货地址和运费，再发布商品")} description={<Link to="/shipping">{t("去设置")}</Link>} />
      </>
    );
  }
  return (
    <>
      <PageTitle extra={<Link to="/products">{t("返回商品列表")}</Link>}>{t("发布商品")}</PageTitle>
      {!creating && (
        <Card title={t("先看看平台上有没有这个产品")} style={{ marginBottom: 16 }}>
          <Input.Search placeholder={t("条形码或商品名称")} enterButton={t("查找")} allowClear loading={q.isFetching} onSearch={(v) => setKeyword(v.trim())} style={{ maxWidth: 480 }} />
          {keyword && !q.isFetching && (
            <div style={{ marginTop: 16 }}>
              {q.data?.length ? (
                <Table<Match>
                  rowKey="productId"
                  dataSource={q.data}
                  pagination={false}
                  scroll={{ x: "max-content" }}
                  columns={[
                    { render: (_, m) => <Thumb src={m.mainImage} /> },
                    { title: t("商品"), render: (_, m) => <>{m.title}<div className="muted">{[m.variants?.join(" / "), m.gtin].filter(Boolean).join(" · ")}</div></> },
                    { render: (_, m) => (m.listed ? <span className="muted">{t("已在你的商品里")}</span> : <Button onClick={() => setSelling(m)}>{t("我也卖这个")}</Button>) },
                  ]}
                />
              ) : (
                <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t("没有找到同款")} />
              )}
            </div>
          )}
          <Button type="link" style={{ paddingInline: 0, marginTop: 16 }} onClick={() => setCreating(true)}>
            {t("没有同款，填写新产品")}
          </Button>
        </Card>
      )}
      {creating && <NewProductForm china={china} />}
      {selling && <SellModal china={china} match={selling} onClose={() => setSelling(undefined)} />}
    </>
  );
}

function SellModal({ china, match, onClose }: { china: boolean; match: Match; onClose: () => void }) {
  const [form] = Form.useForm<{ sellerSku: string; terms: Terms }>();
  const submit = useSubmit();
  const navigate = useNavigate();
  const save = async () => {
    const v = await form.validateFields().catch(() => undefined);
    if (!v) return;
    const r = await submit(() => sellerApi.createOffer({ productId: match.productId, ...v, terms: cleanTerms(v.terms) }), t("已加入你的商品，接着设置售价和库存"));
    if (r) navigate(`/products/${r.value.offerId}`);
  };
  return (
    <Modal open title={match.title} okText={t("加入我的商品")} onOk={save} onCancel={onClose}>
      <Form form={form} layout="vertical" initialValues={{ terms: defaultTerms(china) }}>
        <Form.Item name="sellerSku" label={t("商家货号")} rules={[required]} extra={t("你自己仓里用的编号，买家看不到")}>
          <Input maxLength={64} />
        </Form.Item>
        <TermsFields />
      </Form>
    </Modal>
  );
}

interface ProductForm {
  categoryId: string;
  brandId?: string;
  modelNumber?: string;
  title: string;
  images: string[];
  description?: string;
  bulletPoints?: string;
  attributes?: Record<string, string | string[] | undefined>;
  options?: Record<string, string[] | undefined>;
  variants?: Record<string, { sellerSku?: string; gtin?: string; weight?: string } | undefined>;
  terms: Terms;
}

interface TreeNode {
  value: string;
  title: string;
  selectable: boolean;
  children?: TreeNode[];
}
const tree = (nodes: Category[] = []): TreeNode[] =>
  nodes.map((c) => ({ value: c.categoryId!, title: c.name!, selectable: !!c.leaf, children: c.children?.length ? tree(c.children) : undefined }));

/** 所选规格的全部组合；没选规格时只有一个空组合。 */
export function combinations(attrs: Attr[], chosen: Record<string, string[] | undefined> = {}): Option[][] {
  return attrs
    .filter((a) => chosen[a.attributeId!]?.length)
    .reduce<Option[][]>(
      (rows, a) =>
        rows.flatMap((row) =>
          chosen[a.attributeId!]!.map((id) => [...row, { attributeId: a.attributeId, valueId: id, value: a.values?.find((v) => v.valueId === id)?.value }]),
        ),
      [[]],
    );
}
const comboKey = (o: Option[]) => o.map((x) => x.valueId).join("-") || "single";

function NewProductForm({ china }: { china: boolean }) {
  const [form] = Form.useForm<ProductForm>();
  const navigate = useNavigate();
  const submit = useSubmit();
  // 同一份内容重试用同一个键：网络超时后再点一次不会提交两份
  const lastSubmit = useRef<{ body: string; key: string }>(undefined);
  const [brandKeyword, setBrandKeyword] = useState("");
  const categoryId = Form.useWatch("categoryId", form);
  const chosen = Form.useWatch("options", form);
  const categories = useQuery({ queryKey: ["categories"], queryFn: sellerApi.categories, staleTime: 600_000 });
  const attrs = useQuery({ queryKey: ["attributes", categoryId], queryFn: () => sellerApi.attributes(categoryId), enabled: !!categoryId, staleTime: 600_000 });
  const brands = useQuery({ queryKey: ["brands", brandKeyword], queryFn: () => sellerApi.brands(brandKeyword || undefined), staleTime: 60_000 });
  const variantAttrs = (attrs.data ?? []).filter((a) => a.type === "VARIANT" && a.values?.length);
  const plainAttrs = (attrs.data ?? []).filter((a) => a.type !== "VARIANT");
  const rows = combinations(variantAttrs, chosen);

  const save = async (v: ProductForm) => {
    const body: S["SellerProductSubmitRequest"] = {
      categoryId: v.categoryId,
      brandId: v.brandId,
      modelNumber: v.modelNumber,
      title: v.title.trim(),
      images: v.images,
      description: v.description,
      bulletPoints: (v.bulletPoints ?? "").split("\n").map((x) => x.trim()).filter(Boolean),
      attributes: plainAttrs.flatMap((a): S["SellerProductAttrJson"][] => {
        const raw = v.attributes?.[a.attributeId!];
        if (raw === undefined || raw === "" || (Array.isArray(raw) && !raw.length)) return [];
        if (a.inputType === "SINGLE" || a.inputType === "MULTI") return [{ attributeId: a.attributeId, valueIds: Array.isArray(raw) ? raw : [raw] }];
        return [a.inputType === "NUMBER" ? { attributeId: a.attributeId, number: raw as string } : { attributeId: a.attributeId, text: raw as string }];
      }),
      variants: rows.map((options) => ({ options, ...v.variants?.[comboKey(options)] })),
      terms: cleanTerms(v.terms),
    };
    const text = JSON.stringify(body);
    if (lastSubmit.current?.body !== text) lastSubmit.current = { body: text, key: newIdempotencyKey() };
    const r = await submit(() => sellerApi.submitProduct(body, lastSubmit.current!.key), t("已提交审核，通过后再设置售价和库存"));
    if (r) navigate(r.value.offerIds?.length === 1 ? `/products/${r.value.offerIds[0]}` : "/products");
  };

  const weightRules = [required, { pattern: /^\d{1,5}(\.\d{1,3})?$/, message: t("请填写正确的重量") }];
  return (
    <Form<ProductForm> form={form} layout="vertical" initialValues={{ images: [], terms: defaultTerms(china) }} onFinish={save} scrollToFirstError>
      <Card title={t("基本信息")} style={{ marginBottom: 16 }}>
        <Row gutter={24}>
          <Col xs={24} lg={12}>
            <Form.Item name="categoryId" label={t("类目")} rules={[requiredValue]} extra={t("需要额外资质的类目暂时没有列出，想卖请联系平台")}>
              <TreeSelect
                showSearch={{ treeNodeFilterProp: "title" }}
                treeData={tree(categories.data)}
                onChange={() => form.setFieldsValue({ attributes: undefined, options: undefined, variants: undefined })}
              />
            </Form.Item>
          </Col>
          <Col xs={24} lg={12}>
            <Form.Item name="title" label={t("商品名称")} rules={[required]}>
              <Input maxLength={200} showCount />
            </Form.Item>
          </Col>
          <Col xs={24} lg={12}>
            <Form.Item name="brandId" label={t("品牌（选填）")} extra={t("没有你的品牌请联系平台添加")}>
              <Select allowClear showSearch={{ filterOption: false, onSearch: setBrandKeyword }} options={(brands.data ?? []).map((b) => ({ value: b.brandId!, label: b.name }))} />
            </Form.Item>
          </Col>
          <Col xs={24} lg={12}>
            <Form.Item name="modelNumber" label={t("型号（选填）")}>
              <Input maxLength={64} />
            </Form.Item>
          </Col>
          <Col span={24}>
            <Form.Item name="images" label={t("图片")} rules={[{ type: "array", min: 1, message: t("请至少上传一张图片") }]} extra={t("第一张是主图。建议 800 像素以上，最多 9 张。")}>
              <ImageUpload />
            </Form.Item>
          </Col>
          <Col xs={24} lg={12}>
            <Form.Item name="bulletPoints" label={t("卖点（选填，每行一条）")}>
              <Input.TextArea rows={6} />
            </Form.Item>
          </Col>
          <Col xs={24} lg={12}>
            <Form.Item name="description" label={t("商品描述")}>
              <Input.TextArea rows={6} maxLength={5000} />
            </Form.Item>
          </Col>
        </Row>
      </Card>
      {plainAttrs.length > 0 && (
        <Card title={t("商品属性")} style={{ marginBottom: 16 }}>
          <Row gutter={24}>
            {plainAttrs.map((a) => (
              <Col key={a.attributeId} xs={24} md={12} xl={8}>
                <Form.Item name={["attributes", a.attributeId!]} label={a.unit ? `${a.name} (${a.unit})` : a.name} rules={a.required ? [requiredValue] : []}>
                  {a.inputType === "SINGLE" || a.inputType === "MULTI" ? (
                    <Select allowClear mode={a.inputType === "MULTI" ? "multiple" : undefined} showSearch={{ optionFilterProp: "label" }} options={(a.values ?? []).map((v) => ({ value: v.valueId!, label: v.value }))} />
                  ) : (
                    <Input inputMode={a.inputType === "NUMBER" ? "decimal" : undefined} />
                  )}
                </Form.Item>
              </Col>
            ))}
          </Row>
        </Card>
      )}
      <Card title={t("规格与货号")} style={{ marginBottom: 16 }}>
        {variantAttrs.length > 0 && <p className="muted" style={{ marginTop: 0 }}>{t("有颜色、尺码等区别时在这里选，每个组合单独定价和管库存。没有就跳过。")}</p>}
        {variantAttrs.map((a) => (
          <Form.Item key={a.attributeId} name={["options", a.attributeId!]} label={a.name}>
            <Select mode="multiple" allowClear showSearch={{ optionFilterProp: "label" }} options={(a.values ?? []).map((v) => ({ value: v.valueId!, label: v.value }))} />
          </Form.Item>
        ))}
        {rows.map((options) => {
          const key = comboKey(options);
          return (
            <Flex key={key} gap={16} wrap align="start">
              {options.length > 0 && <strong style={{ minWidth: 120, paddingTop: 36 }}>{options.map((o) => o.value).join(" / ")}</strong>}
              <Form.Item name={["variants", key, "sellerSku"]} label={t("商家货号")} rules={[required]}>
                <Input maxLength={64} />
              </Form.Item>
              <Form.Item name={["variants", key, "gtin"]} label={t("条形码（选填）")} rules={[{ pattern: /^\d{8,14}$/, message: t("条形码是 8 到 14 位数字") }]}>
                <Input maxLength={14} inputMode="numeric" />
              </Form.Item>
              <Form.Item name={["variants", key, "weight"]} label={china ? t("含包装重量（千克）") : t("含包装重量（磅）")} rules={weightRules}>
                <Input inputMode="decimal" style={{ width: 160 }} />
              </Form.Item>
            </Flex>
          );
        })}
      </Card>
      <Card title={t("销售设置")} style={{ marginBottom: 16 }}>
        <TermsFields />
      </Card>
      <Button type="primary" htmlType="submit" size="large">
        {t("提交审核")}
      </Button>
    </Form>
  );
}
