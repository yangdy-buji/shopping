import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request, randomUuid } from "@yuanyuan/api-client";
import { Alert, App, Card, Checkbox, Col, DatePicker, Input, Modal, Popconfirm, Row, Select, Space, Table, Tabs, Tag, TreeSelect, Typography } from "antd";
import { Button, Form } from "../../ui/async";
import type { Dayjs } from "dayjs";
import { useState } from "react";
import { catalogApi, type CategoryItem } from "../../api";
import { label } from "../../dict";
import { useStaffSession } from "../../session";
import { t as tr } from "../../i18n";

type S = AdminComponents["schemas"];
export type TagDefinition = S["TagDefinitionItem"];
type EntityTag = S["EntityTagItem"];
type TagRule = S["TagRuleItem"];

const base = "/api/admin/v1/tags";
const post = <T,>(path: string, body?: unknown) => request<T>(`${base}${path}`, { method: "POST", body: body ?? {} });

const STATUS: Record<string, { label: string; color: string }> = {
  DRAFT: { label: tr("草稿"), color: "default" },
  ACTIVE: { label: tr("启用"), color: "green" },
  DEPRECATED: { label: tr("已废弃（存量生效）"), color: "orange" },
  RETIRED: { label: tr("已退役"), color: "red" },
};
/** 实例标签的来源与状态（entity_tag / order_tag，变更 iteration-5 #758）。 */
export const TAG_SOURCE: Record<string, string> = { OPS: tr("运营"), SELLER: tr("商家"), SYSTEM: tr("系统"), RULE: tr("规则打标") };
export const TAG_STATUS: Record<string, string> = { ACTIVE: tr("生效中"), REVOKED: tr("已撤标") };
const CAPABILITY: Record<string, string> = {
  SEARCHABLE: tr("不可搜索"),
  CARTABLE: tr("不可加购"),
  BUYABLE: tr("不可售"),
  SHOW_PRICE: tr("隐藏价格"),
};
const TARGETS = ["PRODUCT", "OFFER", "CART", "CART_ITEM", "PARENT_ORDER", "ORDER", "ORDER_ITEM"];
const PROPAGATE = ["OFFER", "CART", "CART_ITEM", "ORDER_ITEM", "PARENT_ORDER", "ORDER", "FULFILLMENT", "AFTERSALE"];
const ENTITY_TYPES = ["PRODUCT", "OFFER", "PARENT_ORDER", "ORDER", "ORDER_ITEM"];
/** 内部枚举的中文名（页面内字典，未登记的原样显示）。 */
const ENTITY: Record<string, string> = {
  PRODUCT: tr("产品"),
  OFFER: tr("商品"),
  CART: tr("购物车"),
  CART_ITEM: tr("购物车行"),
  PARENT_ORDER: tr("父订单"),
  ORDER: tr("订单"),
  ORDER_ITEM: tr("订单行"),
  FULFILLMENT: tr("履约"),
  AFTERSALE: tr("售后"),
};
const KIND: Record<string, string> = { TAG: tr("标签"), ATTRIBUTE: tr("属性") };
const VALUE_TYPE: Record<string, string> = { BOOL: tr("是否"), ENUM: tr("枚举"), STRING: tr("文本"), NUMBER: tr("数字"), JSON: tr("结构化（JSON）") };
const WRITER: Record<string, string> = { OPS: tr("运营"), SYSTEM: tr("系统"), BUYER: tr("买家") };
const COMPLIANCE: Record<string, string> = {
  HAZMAT: tr("危险品"),
  LITHIUM_BATTERY: tr("锂电池"),
  PROP65: tr("加州 65 号提案"),
  CHILDREN: tr("儿童产品"),
};
const options = (values: string[], dict: Record<string, string> = {}) => values.map((value) => ({ value, label: dict[value] ?? value }));
const names = (values: string[] | undefined, dict: Record<string, string>, sep = "、") => (values ?? []).map((v) => dict[v] ?? v).join(sep);
/** 列表页统一：sticky 表头、视口内滚动（变更 iteration-5 #797）。 */
const listScroll = (offset: number, x?: number) => ({ x, y: `calc(100vh - ${offset}px)` });
type CatNode = { value: string; title: string; children?: CatNode[] };
const catTree = (nodes: CategoryItem[] = []): CatNode[] =>
  nodes.map((n) => ({ value: n.categoryId!, title: n.name ?? n.categoryId!, children: n.children?.length ? catTree(n.children) : undefined }));
const catNames = (nodes: CategoryItem[] = [], out: Record<string, string> = {}) => {
  for (const n of nodes) {
    out[n.categoryId!] = n.name ?? n.categoryId!;
    catNames(n.children, out);
  }
  return out;
};
const capsText = (caps?: Record<string, boolean> | null) =>
  Object.keys(caps ?? {})
    .map((k) => CAPABILITY[k] ?? k)
    .join("、") || "—";

type DefineForm = {
  code: string;
  kind: string;
  valueType: string;
  enumValues?: { value?: string; label?: string }[];
  targets: string[];
  writableBy: string[];
  propagate?: string[];
  capabilities?: string[];
  buyerVisible?: boolean;
  requiredOnPurchase?: boolean;
  maxLength?: string;
};

/** 表单 → 请求：枚举逐行填写值与展示名（展示名为空用值）；能力只能声明拒绝。 */
export function toDefineRequest(v: DefineForm) {
  return {
    code: v.code.trim(),
    kind: v.kind,
    valueType: v.valueType,
    enumValues:
      v.valueType === "ENUM"
        ? (v.enumValues ?? [])
            .map((e) => ({ value: (e.value ?? "").trim(), label: (e.label ?? "").trim() }))
            .filter((e) => e.value)
            .map((e) => ({ value: e.value, label: e.label || e.value }))
        : [],
    targets: v.targets,
    writableBy: v.writableBy,
    propagate: v.propagate ?? [],
    capabilities: Object.fromEntries((v.capabilities ?? []).map((c) => [c, false])),
    buyerVisible: !!v.buyerVisible,
    sellerVisible: true,
    requiredOnPurchase: !!v.requiredOnPurchase,
    maxLength: v.maxLength ? Number(v.maxLength) : undefined,
  };
}

function DefinitionsTab({ creating, setCreating }: { creating: boolean; setCreating: (v: boolean) => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const session = useStaffSession();
  const me = session.data?.staffId;
  const canEdit = (session.data?.permissions ?? []).some((p) => p === "ext:definition" || p === "*");
  const [proposing, setProposing] = useState<TagDefinition>();
  const list = useQuery({
    queryKey: ["tag-definitions"],
    queryFn: () => request<TagDefinition[]>(`${base}/definitions`),
  });
  const act = async (work: () => Promise<unknown>, done = tr("已保存")) => {
    try {
      await work();
      message.success(done);
      qc.invalidateQueries({ queryKey: ["tag-definitions"] });
      return true;
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
      return false;
    }
  };
  const step = (r: TagDefinition, path: string) =>
    act(() => post(`/definitions/${encodeURIComponent(r.code!)}${path}`, { expectedVersion: r.version }));

  return (
    <>
      <Table<TagDefinition>
        rowKey="code"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={listScroll(360, 1250)}
        loading={list.isPending}
        dataSource={list.data}
        pagination={{ pageSize: 20, showSizeChanger: true, showTotal: (n) => tr("共 {{n}} 条", { n }) }}
        columns={[
          { title: tr("编码"), dataIndex: "code", width: 230, fixed: "left", render: (c: string) => <code>{c}</code> },
          { title: tr("类别"), dataIndex: "kind", width: 80, render: (v: string) => KIND[v] ?? v },
          { title: tr("值类型"), dataIndex: "valueType", width: 90, render: (v: string) => VALUE_TYPE[v] ?? v },
          { title: tr("适用实体"), dataIndex: "targets", width: 200, render: (t: string[]) => names(t, ENTITY) },
          { title: tr("传播"), dataIndex: "propagate", width: 260, render: (t: string[]) => names(t, ENTITY, " → ") || "—" },
          {
            title: tr("能力影响"),
            width: 140,
            render: (_, r) => (
              <Space direction="vertical" size={0}>
                <span>{capsText(r.capabilities)}</span>
                {r.pendingCapabilities && <Tag color="gold">{tr("待复核：")}{capsText(r.pendingCapabilities)}</Tag>}
              </Space>
            ),
          },
          {
            title: tr("状态"),
            dataIndex: "status",
            width: 140,
            render: (s: string) => <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag>,
          },
          {
            title: tr("操作"),
            width: 170,
            fixed: "right",
            render: (_, r) =>
              canEdit && (
                <Space size={0}>
                  {r.status === "DRAFT" && (
                    <Button
                      size="small"
                      type="link"
                      disabled={Object.keys(r.capabilities ?? {}).length > 0 && r.createdBy === me}
                      title={tr("带能力影响的定义须由另一人启用")}
                      onClick={() => step(r, "/activate")}
                    >
                      {tr("启用")}</Button>
                  )}
                  {r.status === "ACTIVE" && !r.pendingCapabilities && (
                    <Button size="small" type="link" onClick={() => setProposing(r)}>
                      {tr("改能力")}</Button>
                  )}
                  {r.pendingCapabilities && (
                    <>
                      <Button
                        size="small"
                        type="link"
                        disabled={r.pendingBy === me}
                        title={tr("提交人不能复核自己的变更")}
                        onClick={() => step(r, "/capabilities/approve")}
                      >
                        {tr("复核通过")}</Button>
                      <Button size="small" type="link" onClick={() => step(r, "/capabilities/reject")}>
                        {tr("驳回")}</Button>
                    </>
                  )}
                  {r.status === "ACTIVE" && (
                    <Popconfirm
                      title={tr("废弃这个定义？")}
                      description={tr("废弃后不能再新打这个标签，已打的继续生效。")}
                      onConfirm={() => step(r, "/deprecate")}
                    >
                      <Button size="small" type="link" danger>
                        {tr("废弃")}</Button>
                    </Popconfirm>
                  )}
                  {r.status === "DEPRECATED" && (
                    <Popconfirm
                      title={tr("退役这个定义？")}
                      description={tr("退役后已打的标签也不再生效，且不能恢复。")}
                      onConfirm={() => step(r, "/retire")}
                    >
                      <Button size="small" type="link" danger>
                        {tr("退役")}</Button>
                    </Popconfirm>
                  )}
                </Space>
              ),
          },
        ]}
      />
      <Modal title={tr("新建定义（草稿）")} open={creating} width={720} footer={null} destroyOnHidden onCancel={() => setCreating(false)}>
        <Form<DefineForm>
          layout="vertical"
          initialValues={{ kind: "TAG", valueType: "BOOL", writableBy: ["OPS"], enumValues: [{}] }}
          onFinish={async (v) => {
            if (await act(() => post("/definitions", toDefineRequest(v)))) {
              setCreating(false);
            }
          }}
        >
          <Form.Item name="code" label={tr("编码（plat.xxx）")} rules={[{ required: true, message: tr("请输入编码") }]}>
            <Input aria-label={tr("编码")} placeholder="plat.some_tag" />
          </Form.Item>
          <Row gutter={16}>
            <Col span={12}>
              <Form.Item name="kind" label={tr("类别")}>
                <Select aria-label={tr("类别")} options={options(["TAG", "ATTRIBUTE"], KIND)} />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item name="valueType" label={tr("值类型")}>
                <Select aria-label={tr("值类型")} options={options(["BOOL", "ENUM", "STRING", "NUMBER", "JSON"], VALUE_TYPE)} />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item noStyle shouldUpdate={(a, b) => a.valueType !== b.valueType}>
            {({ getFieldValue }) =>
              getFieldValue("valueType") === "ENUM" && (
                <Form.List
                  name="enumValues"
                  rules={[
                    {
                      validator: async (_, v?: { value?: string }[]) => {
                        if (!(v ?? []).some((e) => (e?.value ?? "").trim())) throw new Error(tr("请至少填写一个可选值"));
                      },
                    },
                  ]}
                >
                  {(fields, { add, remove }, { errors }) => (
                    <Form.Item label={tr("可选值")} required>
                      {fields.map((f) => (
                        <Row key={f.key} gutter={8} style={{ marginBottom: 8 }}>
                          <Col span={10}>
                            <Form.Item name={[f.name, "value"]} noStyle rules={[{ required: true, whitespace: true, message: tr("请输入值") }]}>
                              <Input aria-label={tr("可选值编码")} placeholder={tr("值，如 GIFT")} />
                            </Form.Item>
                          </Col>
                          <Col span={11}>
                            <Form.Item name={[f.name, "label"]} noStyle>
                              <Input aria-label={tr("可选值展示名")} placeholder={tr("展示名（可空，默认同值）")} />
                            </Form.Item>
                          </Col>
                          <Col span={3}>
                            <Button type="link" danger onClick={() => remove(f.name)}>
                              {tr("删除")}</Button>
                          </Col>
                        </Row>
                      ))}
                      <Button onClick={() => add({})}>{tr("+ 添加可选值")}</Button>
                      <Form.ErrorList errors={errors} />
                    </Form.Item>
                  )}
                </Form.List>
              )
            }
          </Form.Item>
          <Form.Item name="targets" label={tr("适用实体")} rules={[{ required: true, message: tr("请选择适用实体") }]}>
            <Select aria-label={tr("适用实体")} mode="multiple" options={options(TARGETS, ENTITY)} />
          </Form.Item>
          <Row gutter={16}>
            <Col span={12}>
              <Form.Item name="writableBy" label={tr("写入方")} rules={[{ required: true, message: tr("请选择写入方") }]}>
                <Select aria-label={tr("写入方")} mode="multiple" options={options(["OPS", "SYSTEM", "BUYER"], WRITER)} />
              </Form.Item>
            </Col>
            <Col span={12}>
              <Form.Item name="propagate" label={tr("传播链")} extra={tr("按选择顺序依次传播")}>
                <Select aria-label={tr("传播链")} mode="multiple" options={options(PROPAGATE, ENTITY)} />
              </Form.Item>
            </Col>
          </Row>
          <Form.Item name="capabilities" label={tr("能力影响（启用须另一人）")}>
            <Select
              aria-label={tr("能力影响")}
              mode="multiple"
              options={Object.entries(CAPABILITY).map(([value, label]) => ({ value, label }))}
            />
          </Form.Item>
          <Space>
            <Form.Item name="buyerVisible" valuePropName="checked">
              <Checkbox>{tr("买家可见")}</Checkbox>
            </Form.Item>
            <Form.Item name="requiredOnPurchase" valuePropName="checked">
              <Checkbox>{tr("下单必选")}</Checkbox>
            </Form.Item>
          </Space>
          <Button type="primary" htmlType="submit">
            {tr("保存草稿")}</Button>
        </Form>
      </Modal>
      <Modal
        title={tr("改能力：{{value}}", { value: proposing?.code ?? "" })}
        open={!!proposing}
        footer={null}
        destroyOnHidden
        onCancel={() => setProposing(undefined)}
      >
        <Alert type="info" showIcon style={{ marginBottom: 12 }} message={tr("提交后要另一人复核，通过后持有该标签的商品重算能力。")} />
        <Form<{ capabilities?: string[] }>
          layout="vertical"
          initialValues={{ capabilities: Object.keys(proposing?.capabilities ?? {}) }}
          onFinish={async (v) => {
            const ok = await act(() =>
              post(`/definitions/${encodeURIComponent(proposing!.code!)}/capabilities`, {
                capabilities: Object.fromEntries((v.capabilities ?? []).map((c) => [c, false])),
                expectedVersion: proposing!.version,
              }),
            );
            if (ok) setProposing(undefined);
          }}
        >
          <Form.Item name="capabilities" label={tr("能力影响")}>
            <Select
              aria-label={tr("新能力")}
              mode="multiple"
              options={Object.entries(CAPABILITY).map(([value, label]) => ({ value, label }))}
            />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {tr("提交复核")}</Button>
        </Form>
      </Modal>
    </>
  );
}

function InstancesTab() {
  const { message } = App.useApp();
  const [target, setTarget] = useState<{ entityType: string; entityId: string }>();
  const [rows, setRows] = useState<EntityTag[]>();
  const defs = useQuery({
    queryKey: ["tag-definitions"],
    queryFn: () => request<TagDefinition[]>(`${base}/definitions`),
  });
  const codes = (defs.data ?? [])
    .filter((d) => d.status === "ACTIVE" && (!target || (d.targets ?? []).includes(target.entityType)))
    .map((d) => ({ value: d.code!, label: d.code! }));
  const path = () => `/entities/${target!.entityType}/${encodeURIComponent(target!.entityId)}`;
  const load = async (t: { entityType: string; entityId: string }) => {
    setTarget(t);
    try {
      setRows(await request<EntityTag[]>(`${base}/entities/${t.entityType}/${encodeURIComponent(t.entityId)}`));
    } catch (e) {
      message.error(errorMessage(e, tr("查询失败")));
    }
  };
  const run = async (work: () => Promise<EntityTag[]>) => {
    try {
      setRows(await work());
      message.success(tr("已保存"));
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }} size="middle">
      <Form layout="inline" initialValues={{ entityType: "OFFER" }} onFinish={load}>
        <Form.Item name="entityType" label={tr("实体")}>
          <Select aria-label={tr("实体类型")} style={{ width: 200 }} options={options(ENTITY_TYPES, ENTITY)} />
        </Form.Item>
        <Form.Item name="entityId" label={tr("ID / 单号")} rules={[{ required: true, message: tr("请输入 ID 或单号") }]}>
          <Input aria-label={tr("实体 ID")} style={{ width: 240 }} />
        </Form.Item>
        <Button type="primary" htmlType="submit">{tr("查询")}</Button>
      </Form>
      {target && (
        <>
          <Table<EntityTag>
            rowKey="code"
            size="middle"
            pagination={false}
            dataSource={rows}
            columns={[
              { title: tr("标签"), dataIndex: "code", render: (c: string) => <code>{c}</code> },
              { title: tr("值"), dataIndex: "value", render: (v: string) => v || "—" },
              { title: tr("来源"), dataIndex: "source", render: (v?: string) => label(TAG_SOURCE, v) },
              {
                title: tr("状态"),
                dataIndex: "status",
                render: (v?: string) => <Tag color={v === "ACTIVE" ? "green" : "default"}>{label(TAG_STATUS, v)}</Tag>,
              },
              { title: tr("到期"), dataIndex: "expireAt", render: (v?: string) => (v ? new Date(v).toLocaleString("zh-CN") : "—") },
              {
                title: tr("操作"),
                render: (_, r) =>
                  r.status === "ACTIVE" && (
                    <Button
                      size="small"
                      type="link"
                      danger
                      onClick={() =>
                        run(() => request<EntityTag[]>(`${base}${path()}/${encodeURIComponent(r.code!)}`, { method: "DELETE" }))
                      }
                    >
                      {tr("撤标")}</Button>
                  ),
              },
            ]}
          />
          <Form
            layout="inline"
            onFinish={(v: { code: string; value?: string; expireAt?: Dayjs | null }) =>
              run(() =>
                post<EntityTag[]>(path(), {
                  code: v.code,
                  value: v.value,
                  expireAt: v.expireAt ? v.expireAt.toDate().toISOString() : undefined,
                }),
              )
            }
          >
            <Form.Item name="code" label={tr("打标")} rules={[{ required: true, message: tr("请选择标签") }]}>
              <Select aria-label={tr("标签")} style={{ width: 240 }} options={codes} showSearch />
            </Form.Item>
            <Form.Item name="value" label={tr("值")}>
              <Input aria-label={tr("标签值")} style={{ width: 200 }} placeholder={tr("是否类标签可不填")} />
            </Form.Item>
            <Form.Item name="expireAt" label={tr("到期（商品标）")}>
              <DatePicker aria-label={tr("到期时间")} showTime style={{ width: 200 }} placeholder={tr("不填为长期")} />
            </Form.Item>
            <Button type="primary" htmlType="submit">
              {tr("打标")}</Button>
          </Form>
        </>
      )}
      <Card size="small" title={tr("批量打标（商品与 offer，一次最多 500 个）")}>
        <Form
          layout="vertical"
          initialValues={{ entityType: "OFFER" }}
          onFinish={async (v: { entityType: string; ids: string; code: string; value?: string }) => {
            try {
              const r = await post<S["BatchTagResponse"]>("/batch", {
                batchNo: randomUuid(),
                entityType: v.entityType,
                entityIds: v.ids.split(/[\s,]+/).filter(Boolean),
                code: v.code,
                value: v.value,
              });
              message.success(tr("成功 {{succeeded}} 个，失败 {{failed}} 个", { succeeded: r.succeeded, failed: r.failed }));
            } catch (e) {
              message.error(errorMessage(e, tr("操作失败")));
            }
          }}
        >
          <Space wrap>
            <Form.Item name="entityType" label={tr("实体")}>
              <Select aria-label={tr("批量实体类型")} style={{ width: 200 }} options={options(["PRODUCT", "OFFER"], ENTITY)} />
            </Form.Item>
            <Form.Item name="code" label={tr("标签")} rules={[{ required: true, message: tr("请选择标签") }]}>
              <Select
                aria-label={tr("批量标签")}
                style={{ width: 240 }}
                showSearch
                options={(defs.data ?? [])
                  .filter((d) => d.status === "ACTIVE")
                  .map((d) => ({ value: d.code!, label: d.code! }))}
              />
            </Form.Item>
            <Form.Item name="value" label={tr("值")}>
              <Input aria-label={tr("批量值")} style={{ width: 200 }} />
            </Form.Item>
          </Space>
          <Form.Item
            name="ids"
            label={tr("ID（逗号或换行分隔）")}
            rules={[
              { required: true, message: tr("请输入 ID") },
              {
                validator: async (_, v?: string) => {
                  if ((v ?? "").split(/[\s,]+/).filter(Boolean).length > 500) throw new Error(tr("一次最多 500 个，请分批提交"));
                },
              },
            ]}
          >
            <Input.TextArea aria-label={tr("批量 ID")} rows={3} />
          </Form.Item>
          <Button htmlType="submit">{tr("批量打标")}</Button>
        </Form>
      </Card>
      <Card size="small" title={tr("商品上买家可选属性（如礼品装箱单）")}>
        <Form
          layout="inline"
          onFinish={async (v: { offerId: string; code: string; values: string[]; required?: boolean }) => {
            try {
              await request(`${base}/offers/${encodeURIComponent(v.offerId)}/attr-options`, {
                method: "PUT",
                body: {
                  options: [
                    { code: v.code, values: v.values.map((x) => x.trim()).filter(Boolean), required: !!v.required },
                  ],
                },
              });
              message.success(tr("已保存"));
            } catch (e) {
              message.error(errorMessage(e, tr("操作失败")));
            }
          }}
        >
          <Form.Item name="offerId" label={tr("商品 ID")} rules={[{ required: true, message: tr("请输入商品 ID") }]}>
            <Input aria-label={tr("可选属性 offer")} style={{ width: 200 }} />
          </Form.Item>
          <Form.Item name="code" label={tr("属性")} rules={[{ required: true, message: tr("请选择") }]}>
            <Select
              aria-label={tr("可选属性")}
              style={{ width: 200 }}
              options={(defs.data ?? [])
                .filter((d) => d.status === "ACTIVE" && (d.targets ?? []).includes("CART_ITEM"))
                .map((d) => ({ value: d.code!, label: d.code! }))}
            />
          </Form.Item>
          <Form.Item name="values" label={tr("可选值")} rules={[{ required: true, type: "array", min: 1, message: tr("请至少输入一个可选值") }]}>
            <Select
              mode="tags"
              aria-label={tr("可选值列表")}
              style={{ width: 260 }}
              tokenSeparators={[",", " "]}
              open={false}
              suffixIcon={null}
              placeholder={tr("输入后回车，如 STANDARD")}
            />
          </Form.Item>
          <Form.Item name="required" valuePropName="checked">
            <Checkbox>{tr("必选")}</Checkbox>
          </Form.Item>
          <Button htmlType="submit">{tr("保存")}</Button>
        </Form>
      </Card>
    </Space>
  );
}

function RulesTab() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const rules = useQuery({ queryKey: ["tag-rules"], queryFn: () => request<TagRule[]>(`${base}/rules`) });
  const defs = useQuery({
    queryKey: ["tag-definitions"],
    queryFn: () => request<TagDefinition[]>(`${base}/definitions`),
  });
  const categories = useQuery({ queryKey: ["catalog-categories"], queryFn: catalogApi.categories });
  const brands = useQuery({ queryKey: ["catalog-brands"], queryFn: catalogApi.brands });
  const catList = Array.isArray(categories.data) ? categories.data : [];
  const catName = catNames(catList);
  const brandName = Object.fromEntries((Array.isArray(brands.data) ? brands.data : []).map((b) => [b.brandId!, b.name ?? b.brandId!]));
  const idList = (ids: string[] | undefined, dict: Record<string, string>) => (ids ?? []).map((id) => dict[id] ?? id).join("、") || "—";
  return (
    <Space direction="vertical" style={{ width: "100%" }} size="middle">
      <Typography.Text type="secondary">
        {tr("规则把平台标打在产品上（对其全部 offer 生效），每小时全量扫描；不再命中或停用后撤掉规则打的标。运营手工打的同一标签不覆盖。")}</Typography.Text>
      <Table<TagRule>
        rowKey="ruleId"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={listScroll(520)}
        loading={rules.isPending}
        pagination={false}
        dataSource={rules.data}
        columns={[
          { title: tr("标签"), dataIndex: "code", render: (c: string) => <code>{c}</code> },
          { title: tr("类目"), render: (_, r) => idList(r.condition?.categoryIds as string[] | undefined, catName) },
          { title: tr("品牌"), render: (_, r) => idList(r.condition?.brandIds as string[] | undefined, brandName) },
          { title: tr("合规属性"), render: (_, r) => names(r.condition?.compliance, COMPLIANCE) || "—" },
          {
            title: tr("状态"),
            dataIndex: "enabled",
            width: 90,
            render: (v: boolean) => <Tag color={v ? "green" : "default"}>{v ? tr("启用") : tr("停用")}</Tag>,
          },
          {
            title: tr("操作"),
            width: 90,
            render: (_, r) => (
              <Button
                size="small"
                type="link"
                onClick={async () => {
                  try {
                    await post("/rules", {
                      ruleId: r.ruleId,
                      code: r.code,
                      value: r.value,
                      condition: r.condition,
                      enabled: !r.enabled,
                      expectedVersion: r.version,
                    });
                    qc.invalidateQueries({ queryKey: ["tag-rules"] });
                  } catch (e) {
                    message.error(errorMessage(e, tr("操作失败")));
                  }
                }}
              >
                {r.enabled ? tr("停用") : tr("启用")}
              </Button>
            ),
          },
        ]}
      />
      <Card size="small" title={tr("新增规则（类目、品牌、合规属性同时满足才命中；不选的条件不限）")}>
        <Form
          layout="inline"
          style={{ rowGap: 12 }}
          onFinish={async (v: { code: string; categoryIds?: string[]; brandIds?: string[]; compliance?: string[] }) => {
            try {
              await post("/rules", {
                code: v.code,
                enabled: true,
                condition: { categoryIds: v.categoryIds ?? [], brandIds: v.brandIds ?? [], compliance: v.compliance ?? [] },
              });
              message.success(tr("已保存"));
              qc.invalidateQueries({ queryKey: ["tag-rules"] });
            } catch (e) {
              message.error(errorMessage(e, tr("操作失败")));
            }
          }}
        >
          <Form.Item name="code" label={tr("标签")} rules={[{ required: true, message: tr("请选择标签") }]}>
            <Select
              aria-label={tr("规则标签")}
              style={{ width: 220 }}
              options={(defs.data ?? [])
                .filter((d) => d.status === "ACTIVE" && (d.targets ?? []).includes("PRODUCT"))
                .map((d) => ({ value: d.code!, label: d.code! }))}
            />
          </Form.Item>
          <Form.Item name="categoryIds" label={tr("类目（含子类目）")}>
            {catList.length === 0 ? (
              // 没有类目读取权限（或类目树为空）时退回手填类目 ID
              <Select
                aria-label={tr("规则类目")}
                mode="tags"
                open={false}
                suffixIcon={null}
                tokenSeparators={[",", " "]}
                style={{ width: 260 }}
                placeholder={tr("类目 ID，输入后回车")}
              />
            ) : (
              <TreeSelect
                aria-label={tr("规则类目")}
                multiple
                showSearch
                treeNodeFilterProp="title"
                style={{ width: 260 }}
                maxTagCount="responsive"
                placeholder={tr("不限")}
                treeData={catTree(catList)}
              />
            )}
          </Form.Item>
          <Form.Item name="brandIds" label={tr("品牌")}>
            <Select
              aria-label={tr("规则品牌")}
              // tags：可从品牌列表选，也可手填品牌 ID（没有品牌读取权限时列表为空）
              mode="tags"
              showSearch
              optionFilterProp="label"
              style={{ width: 220 }}
              maxTagCount="responsive"
              placeholder={tr("不限")}
              options={Object.entries(brandName).map(([value, label]) => ({ value, label }))}
            />
          </Form.Item>
          <Form.Item name="compliance" label={tr("合规属性")}>
            <Select
              aria-label={tr("规则合规属性")}
              mode="multiple"
              style={{ width: 220 }}
              placeholder={tr("不限")}
              options={options(["HAZMAT", "LITHIUM_BATTERY", "PROP65", "CHILDREN"], COMPLIANCE)}
            />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {tr("新增规则")}</Button>
          <Button
            style={{ marginLeft: 8 }}
            onClick={async () => {
              try {
                const r = await post<S["ApplyTagRulesResponse"]>("/rules/apply");
                message.success(tr("变更 {{changed}} 个实例", { changed: r.changed }));
              } catch (e) {
                message.error(errorMessage(e, tr("操作失败")));
              }
            }}
          >
            {tr("立即执行")}</Button>
        </Form>
      </Card>
    </Space>
  );
}

/** 标签与扩展属性（管理后台 #22，专题“模型扩展与打标”）：定义与能力双人复核、实例打标与批量、规则打标。 */
export function TagsPage() {
  const session = useStaffSession();
  const perms = session.data?.permissions ?? [];
  const has = (p: string) => perms.includes(p) || perms.includes("*");
  const [tab, setTab] = useState("defs");
  const [creating, setCreating] = useState(false);
  return (
    <Card
      title={tr("标签与扩展属性")}
      // 主操作放在卡片右上角，只在“定义”页签显示（UX 第二轮）
      extra={
        tab === "defs" && has("ext:definition") ? (
          <Button type="primary" onClick={() => setCreating(true)}>
            {tr("新建定义")}</Button>
        ) : null
      }
    >
      <Tabs
        activeKey={tab}
        onChange={setTab}
        items={[
          { key: "defs", label: tr("定义"), children: <DefinitionsTab creating={creating} setCreating={setCreating} /> },
          ...(has("ext:tag") ? [{ key: "instances", label: tr("打标"), children: <InstancesTab /> }] : []),
          ...(has("ext:definition") ? [{ key: "rules", label: tr("规则打标"), children: <RulesTab /> }] : []),
        ]}
      />
    </Card>
  );
}
