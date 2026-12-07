import { siteCurrency, useChinaSite } from "../../site";
import { useQuery } from "@tanstack/react-query";
import { errorMessage, newIdempotencyKey, request } from "@yuanyuan/api-client";
import { App, Button, Card, Col, Form, Input, Row, Select, Space, Switch, Table, Tabs, TreeSelect } from "antd";
import { useState } from "react";
import { catalogApi } from "../../api";
import { leafTreeData } from "../product/CategoriesPage";
import { LICENSE_TYPE_LABEL, LICENSE_TYPES, SERVICE_TYPES } from "./serviceApi";
import { t as tr } from "../../i18n";

type Binding = {
  serviceOfferId: string;
  mode: string;
  exclusiveGroup?: string | null;
  requiresOnSite: boolean;
  sortOrder: number;
};

type CreateService = {
  categoryId: string;
  brandId: string;
  title: string;
  kind: string;
  price: string;
  requiredLicenses?: string | string[];
  includes?: string | string[];
  excludes?: string | string[];
  completedServiceRefund: string;
};

/** 逗号分隔的字符串或标签输入的数组 → 去空白的数组。 */
const list = (v?: string | string[]) =>
  (Array.isArray(v) ? v : (v ?? "").split(/[,，\n]/))
    .map((x) => x.trim())
    .filter(Boolean);
const TAGS = { mode: "tags" as const, open: false, tokenSeparators: [",", "，"], style: { width: "100%" } };

/**
 * 新建服务商品：产品（type = SERVICE + serviceSpec）→ 服务 offer → 内容审核 → 设价，走既有接口，每一步按各自权限校验（迭代 6 切片 6A）。
 * 上架后在“商品搭配”里绑定到主商品；服务 offer 不能单独购买、不进搜索。
 */
export async function createServiceOffer(v: CreateService, china = false): Promise<string> {
  const family = await request<{ id: string }>("/api/admin/v1/product-library/families", {
    method: "POST",
    body: { categoryId: v.categoryId, brandId: v.brandId, name: v.title, variantAttrIds: [] },
  });
  const sku = `SVC-${newIdempotencyKey().slice(0, 8)}`;
  const product = await request<{ productId: string }>("/api/admin/v1/product-library/products", {
    method: "POST",
    body: {
      requestId: newIdempotencyKey(),
      familyId: family.id,
      type: "SERVICE",
      modelNumber: sku,
      title: v.title,
      variantAttrs: [],
      attrs: [],
      serviceSpec: {
        kind: v.kind,
        requiresAppointment: true,
        sameVisitAsDelivery: v.kind === "DELIVERY_INSTALL" || v.kind === "DELIVERY_UPGRADE",
        requiredLicenses: list(v.requiredLicenses),
        completedServiceRefund: v.completedServiceRefund,
        includes: list(v.includes),
        excludes: list(v.excludes),
      },
    },
  });
  const offer = await request<{ offerId: string }>("/api/admin/v1/offers", {
    method: "POST",
    body: {
      sellerSku: sku,
      productId: product.productId,
      fulfillmentType: "SERVICE_APPOINTMENT",
      returnPolicy: { returnable: false, returnDays: 0, buyerPaysReturnShipping: false, policyVersion: "service-v1" },
      publishIntent: true,
    },
  });
  await request(`/api/admin/v1/product-reviews/offers/${offer.offerId}/content-review`, {
    method: "POST",
    body: { approve: true },
  });
  await request("/api/admin/v1/prices/changes", {
    method: "POST",
    body: {
      requestId: newIdempotencyKey(),
      reason: "service offer",
      items: [{ offerId: offer.offerId, type: "REGULAR", amount: { amount: v.price, currency: siteCurrency(china) } }],
    },
  });
  return offer.offerId;
}

type FieldProps = { value?: string; onChange?: (v?: string) => void };

/** 后台类目树（只有叶子可选）；没有类目查看权限或取不到时退回输入类目 ID。 */
function CategoryField({ value, onChange }: FieldProps) {
  const cats = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories, retry: false, staleTime: 5 * 60_000 });
  if (!cats.data?.length)
    return <Input aria-label={tr("类目 ID")} placeholder={tr("类目 ID")} value={value} onChange={(e) => onChange?.(e.target.value)} />;
  return (
    <TreeSelect
      aria-label={tr("类目")}
      showSearch
      allowClear
      treeNodeFilterProp="title"
      placeholder={tr("选择叶子类目")}
      value={value || undefined}
      onChange={(v) => onChange?.(v ?? undefined)}
      treeData={leafTreeData(cats.data)}
    />
  );
}

/** 品牌下拉；没有品牌查看权限或取不到时退回输入品牌 ID。 */
function BrandField({ value, onChange }: FieldProps) {
  const brands = useQuery({ queryKey: ["catalog-brands"], queryFn: catalogApi.brands, retry: false, staleTime: 5 * 60_000 });
  if (!brands.data?.length)
    return <Input aria-label={tr("品牌 ID")} placeholder={tr("品牌 ID")} value={value} onChange={(e) => onChange?.(e.target.value)} />;
  return (
    <Select
      aria-label={tr("品牌")}
      showSearch
      allowClear
      optionFilterProp="label"
      placeholder={tr("选择品牌")}
      value={value || undefined}
      onChange={(v) => onChange?.(v ?? undefined)}
      options={brands.data.map((b) => ({ value: b.brandId!, label: b.name }))}
    />
  );
}

/** 服务商品配置：新建服务、主商品搭配（offer_service）、仓库到仓提货能力。 */
export function ServiceCatalogPage() {
  const { message } = App.useApp();
  const china = useChinaSite();
  const [form] = Form.useForm<CreateService>();
  const [created, setCreated] = useState<string | null>(null);
  const [offerId, setOfferId] = useState("");
  const [bindings, setBindings] = useState<Binding[]>([]);
  const [newId, setNewId] = useState("");
  const [warehouseId, setWarehouseId] = useState("");
  const [capability, setCapability] = useState({ serviceType: "DELIVERY_INSTALL", providerId: "", zipPrefixes: "" });

  const run = async (fn: () => Promise<void>) => {
    try {
      await fn();
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };

  const load = () =>
    run(async () => {
      setBindings(await request<Binding[]>(`/api/admin/v1/offers/${offerId}/services`));
    });
  const save = () =>
    run(async () => {
      await request(`/api/admin/v1/offers/${offerId}/services`, { method: "PUT", body: bindings });
      message.success(tr("已保存"));
    });
  const patch = (i: number, p: Partial<Binding>) => setBindings(bindings.map((b, x) => (x === i ? { ...b, ...p } : b)));

  return (
    <Card title={tr("服务商品配置")}>
      <Tabs
        items={[
          {
            key: "create",
            label: tr("新建服务"),
            children: (
              <Form
                form={form}
                layout="vertical"
                style={{ maxWidth: 960 }}
                initialValues={{ kind: "INSTALL", completedServiceRefund: "SELLER_FAULT" }}
                onFinish={(v) =>
                  run(async () => {
                    setCreated(await createServiceOffer(v, china));
                    message.success(tr("已创建"));
                  })
                }
              >
                <Row gutter={16}>
                  <Col span={12}>
                    <Form.Item name="title" label={tr("服务名称")} rules={[{ required: true, message: tr("请输入服务名称") }]}>
                      <Input />
                    </Form.Item>
                  </Col>
                  <Col span={12}>
                    <Form.Item name="kind" label={tr("服务类型")}>
                      <Select options={SERVICE_TYPES} />
                    </Form.Item>
                  </Col>
                  <Col span={8}>
                    <Form.Item name="categoryId" label={tr("类目")} rules={[{ required: true, message: tr("请选择类目") }]}>
                      <CategoryField />
                    </Form.Item>
                  </Col>
                  <Col span={8}>
                    <Form.Item name="brandId" label={tr("品牌")} rules={[{ required: true, message: tr("请选择品牌") }]}>
                      <BrandField />
                    </Form.Item>
                  </Col>
                  <Col span={8}>
                    <Form.Item
                      name="price"
                      label={tr("价格")}
                      rules={[{ required: true, pattern: /^\d+(\.\d{1,2})?$/, message: tr("请输入金额，最多两位小数") }]}
                    >
                      <Input addonAfter={tr("美元")} />
                    </Form.Item>
                  </Col>
                  <Col span={12}>
                    <Form.Item name="requiredLicenses" label={tr("所需资质")} extra={tr("上门人员须持有的资质，可多选")}>
                      <Select
                        mode="multiple"
                        allowClear
                        aria-label={tr("所需资质")}
                        placeholder={tr("不需要资质可不选")}
                        options={LICENSE_TYPES.map((value) => ({ value, label: LICENSE_TYPE_LABEL[value] ?? value }))}
                      />
                    </Form.Item>
                  </Col>
                  <Col span={12}>
                    <Form.Item name="completedServiceRefund" label={tr("退货时已完工服务费")}>
                      <Select
                        options={[
                          { value: "SELLER_FAULT", label: tr("商家责任才退（默认）") },
                          { value: "ALWAYS", label: tr("总是退") },
                          { value: "NEVER", label: tr("不退") },
                        ]}
                      />
                    </Form.Item>
                  </Col>
                  <Col span={12}>
                    <Form.Item name="includes" label={tr("包含内容")} extra={tr("每项输入后回车添加")}>
                      <Select {...TAGS} aria-label={tr("包含内容")} />
                    </Form.Item>
                  </Col>
                  <Col span={12}>
                    <Form.Item name="excludes" label={tr("不包含内容")} extra={tr("每项输入后回车添加")}>
                      <Select {...TAGS} aria-label={tr("不包含内容")} />
                    </Form.Item>
                  </Col>
                </Row>
                <Button type="primary" htmlType="submit">
                  {tr("创建")}</Button>
                {created && <span style={{ marginLeft: 12 }}>{tr("已创建服务 offer：")}{created}</span>}
              </Form>
            ),
          },
          {
            key: "bind",
            label: tr("商品搭配"),
            children: (
              <Space direction="vertical" style={{ width: "100%" }}>
                <Space>
                  <Input aria-label={tr("主商品 offer id")} placeholder={tr("主商品 offer id")} value={offerId} onChange={(e) => setOfferId(e.target.value)} />
                  <Button disabled={!offerId} onClick={load}>
                    {tr("读取")}</Button>
                </Space>
                <Table<Binding>
                  rowKey="serviceOfferId"
                  size="small"
                  pagination={false}
                  dataSource={bindings}
                  columns={[
                    { title: tr("服务 offer"), dataIndex: "serviceOfferId" },
                    {
                      title: tr("方式"),
                      render: (_, b, i) => (
                        <Select
                          aria-label={tr("方式")}
                          value={b.mode}
                          onChange={(mode) => patch(i, { mode })}
                          options={[
                            { value: "OPTIONAL", label: tr("可选加购") },
                            { value: "INCLUDED", label: tr("含在售价") },
                          ]}
                        />
                      ),
                    },
                    {
                      title: tr("互斥组"),
                      render: (_, b, i) => (
                        <Input aria-label={tr("互斥组")} value={b.exclusiveGroup ?? ""} onChange={(e) => patch(i, { exclusiveGroup: e.target.value })} />
                      ),
                    },
                    {
                      title: tr("须搭配上门服务"),
                      render: (_, b, i) => <Switch aria-label={tr("须搭配上门服务")} checked={b.requiresOnSite} onChange={(requiresOnSite) => patch(i, { requiresOnSite })} />,
                    },
                    {
                      title: tr("操作"),
                      render: (_, b) => (
                        <Button type="link" size="small" danger onClick={() => setBindings(bindings.filter((x) => x !== b))}>
                          {tr("移除")}</Button>
                      ),
                    },
                  ]}
                />
                <Space>
                  <Input aria-label={tr("服务 offer id")} placeholder={tr("服务 offer id")} value={newId} onChange={(e) => setNewId(e.target.value)} />
                  <Button
                    disabled={!newId}
                    onClick={() => {
                      setBindings([...bindings, { serviceOfferId: newId, mode: "OPTIONAL", requiresOnSite: false, sortOrder: bindings.length }]);
                      setNewId("");
                    }}
                  >
                    {tr("添加")}</Button>
                  <Button type="primary" disabled={!offerId} onClick={save}>
                    {tr("保存")}</Button>
                </Space>
              </Space>
            ),
          },
          {
            key: "capability",
            label: tr("仓库提货能力"),
            children: (
              <Form layout="vertical" style={{ maxWidth: 520 }}>
                <Form.Item label={tr("仓库 ID")} required>
                  <Input aria-label={tr("仓库 id")} placeholder={tr("仓库 id")} value={warehouseId} onChange={(e) => setWarehouseId(e.target.value)} />
                </Form.Item>
                <Form.Item label={tr("服务类型")}>
                  <Select
                    aria-label={tr("服务类型")}
                    value={capability.serviceType}
                    onChange={(serviceType) => setCapability({ ...capability, serviceType })}
                    options={SERVICE_TYPES.filter((t) => t.value === "DELIVERY_INSTALL" || t.value === "DELIVERY_UPGRADE")}
                  />
                </Form.Item>
                <Form.Item label={tr("服务方 ID")} extra={tr("留空表示由仓库自有人员上门")}>
                  <Input aria-label={tr("服务方 id")} placeholder={tr("服务方 id")} value={capability.providerId} onChange={(e) => setCapability({ ...capability, providerId: e.target.value })} />
                </Form.Item>
                <Form.Item label={tr("覆盖的邮编前缀")} required extra={tr("多个用逗号分隔，如 946, 947；保存会整体替换该仓的能力")}>
                  <Input aria-label={tr("邮编前缀")} placeholder={tr("邮编前缀（逗号分隔）")} value={capability.zipPrefixes} onChange={(e) => setCapability({ ...capability, zipPrefixes: e.target.value })} />
                </Form.Item>
                <Button
                  type="primary"
                  disabled={!warehouseId || !capability.zipPrefixes}
                  onClick={() =>
                    run(async () => {
                      await request(`/api/admin/v1/inventory/warehouses/${warehouseId}/service-capabilities`, {
                        method: "PUT",
                        body: {
                          capabilities: [
                            {
                              serviceType: capability.serviceType,
                              providerId: capability.providerId || undefined,
                              zipPrefixes: list(capability.zipPrefixes),
                              enabled: true,
                            },
                          ],
                        },
                      });
                      message.success(tr("已保存（整体替换该仓能力）"));
                    })
                  }
                >
                  {tr("保存")}</Button>
              </Form>
            ),
          },
        ]}
      />
    </Card>
  );
}
