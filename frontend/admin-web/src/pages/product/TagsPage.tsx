import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request, randomUuid } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Checkbox, Form, Input, Modal, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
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
const options = (values: string[]) => values.map((value) => ({ value, label: value }));
const capsText = (caps?: Record<string, boolean> | null) =>
  Object.keys(caps ?? {})
    .map((k) => CAPABILITY[k] ?? k)
    .join("、") || "—";

type DefineForm = {
  code: string;
  kind: string;
  valueType: string;
  enumText?: string;
  targets: string[];
  writableBy: string[];
  propagate?: string[];
  capabilities?: string[];
  buyerVisible?: boolean;
  requiredOnPurchase?: boolean;
  maxLength?: string;
};

/** 表单 → 请求：枚举每行 value|展示名；能力只能声明拒绝。 */
export function toDefineRequest(v: DefineForm) {
  return {
    code: v.code.trim(),
    kind: v.kind,
    valueType: v.valueType,
    enumValues:
      v.valueType === "ENUM"
        ? (v.enumText ?? "")
            .split("\n")
            .map((l) => l.trim())
            .filter(Boolean)
            .map((l) => {
              const [value, label] = l.split("|");
              return { value: value.trim(), label: (label ?? value).trim() };
            })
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

function DefinitionsTab() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const session = useStaffSession();
  const me = session.data?.staffId;
  const canEdit = (session.data?.permissions ?? []).some((p) => p === "ext:definition" || p === "*");
  const [creating, setCreating] = useState(false);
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
      {canEdit && (
        <Button type="primary" style={{ marginBottom: 12 }} onClick={() => setCreating(true)}>
          {tr("新建定义")}</Button>
      )}
      <Table<TagDefinition>
        rowKey="code"
        size="small"
        loading={list.isPending}
        dataSource={list.data}
        pagination={false}
        columns={[
          { title: tr("编码"), dataIndex: "code", render: (c: string) => <code>{c}</code> },
          { title: tr("类别"), dataIndex: "kind" },
          { title: tr("值类型"), dataIndex: "valueType" },
          { title: tr("适用实体"), dataIndex: "targets", render: (t: string[]) => (t ?? []).join("、") },
          { title: tr("传播"), dataIndex: "propagate", render: (t: string[]) => (t ?? []).join(" → ") || "—" },
          {
            title: tr("能力影响"),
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
            render: (s: string) => <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag>,
          },
          {
            title: tr("操作"),
            render: (_, r) =>
              canEdit && (
                <Space wrap>
                  {r.status === "DRAFT" && (
                    <Button
                      size="small"
                      disabled={Object.keys(r.capabilities ?? {}).length > 0 && r.createdBy === me}
                      title={tr("带能力影响的定义须由另一人启用")}
                      onClick={() => step(r, "/activate")}
                    >
                      {tr("启用")}</Button>
                  )}
                  {r.status === "ACTIVE" && !r.pendingCapabilities && (
                    <Button size="small" onClick={() => setProposing(r)}>
                      {tr("改能力")}</Button>
                  )}
                  {r.pendingCapabilities && (
                    <>
                      <Button
                        size="small"
                        type="primary"
                        disabled={r.pendingBy === me}
                        title={tr("提交人不能复核自己的变更")}
                        onClick={() => step(r, "/capabilities/approve")}
                      >
                        {tr("复核通过")}</Button>
                      <Button size="small" onClick={() => step(r, "/capabilities/reject")}>
                        {tr("驳回")}</Button>
                    </>
                  )}
                  {r.status === "ACTIVE" && (
                    <Button size="small" danger onClick={() => step(r, "/deprecate")}>
                      {tr("废弃")}</Button>
                  )}
                  {r.status === "DEPRECATED" && (
                    <Button size="small" danger onClick={() => step(r, "/retire")}>
                      {tr("退役")}</Button>
                  )}
                </Space>
              ),
          },
        ]}
      />
      <Modal title={tr("新建定义（草稿）")} open={creating} footer={null} destroyOnHidden onCancel={() => setCreating(false)}>
        <Form<DefineForm>
          layout="vertical"
          initialValues={{ kind: "TAG", valueType: "BOOL", writableBy: ["OPS"] }}
          onFinish={async (v) => {
            if (await act(() => post("/definitions", toDefineRequest(v)))) {
              setCreating(false);
            }
          }}
        >
          <Form.Item name="code" label={tr("编码（plat.xxx）")} rules={[{ required: true, message: tr("请输入编码") }]}>
            <Input aria-label={tr("编码")} placeholder="plat.some_tag" />
          </Form.Item>
          <Space>
            <Form.Item name="kind" label={tr("类别")}>
              <Select aria-label={tr("类别")} style={{ width: 140 }} options={options(["TAG", "ATTRIBUTE"])} />
            </Form.Item>
            <Form.Item name="valueType" label={tr("值类型")}>
              <Select
                aria-label={tr("值类型")}
                style={{ width: 140 }}
                options={options(["BOOL", "ENUM", "STRING", "NUMBER", "JSON"])}
              />
            </Form.Item>
          </Space>
          <Form.Item noStyle shouldUpdate={(a, b) => a.valueType !== b.valueType}>
            {({ getFieldValue }) =>
              getFieldValue("valueType") === "ENUM" && (
                <Form.Item name="enumText" label={tr("可选值（每行 值|展示名）")} rules={[{ required: true, message: tr("请填写可选值") }]}>
                  <Input.TextArea aria-label={tr("可选值")} rows={3} />
                </Form.Item>
              )
            }
          </Form.Item>
          <Form.Item name="targets" label={tr("适用实体")} rules={[{ required: true, message: tr("请选择适用实体") }]}>
            <Select aria-label={tr("适用实体")} mode="multiple" options={options(TARGETS)} />
          </Form.Item>
          <Form.Item name="writableBy" label={tr("写入方")} rules={[{ required: true, message: tr("请选择写入方") }]}>
            <Select aria-label={tr("写入方")} mode="multiple" options={options(["OPS", "SYSTEM", "BUYER"])} />
          </Form.Item>
          <Form.Item name="propagate" label={tr("传播链")}>
            <Select aria-label={tr("传播链")} mode="multiple" options={options(PROPAGATE)} />
          </Form.Item>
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
          <Select aria-label={tr("实体类型")} style={{ width: 160 }} options={options(ENTITY_TYPES)} />
        </Form.Item>
        <Form.Item name="entityId" label={tr("ID / 单号")} rules={[{ required: true, message: tr("请输入") }]}>
          <Input aria-label={tr("实体 ID")} style={{ width: 240 }} />
        </Form.Item>
        <Button htmlType="submit">{tr("查询")}</Button>
      </Form>
      {target && (
        <>
          <Table<EntityTag>
            rowKey="code"
            size="small"
            pagination={false}
            dataSource={rows}
            columns={[
              { title: tr("标签"), dataIndex: "code", render: (c: string) => <code>{c}</code> },
              { title: tr("值"), dataIndex: "value", render: (v: string) => v || "—" },
              { title: tr("来源"), dataIndex: "source", render: (v?: string) => label(TAG_SOURCE, v) },
              { title: tr("状态"), dataIndex: "status", render: (v?: string) => label(TAG_STATUS, v) },
              { title: tr("到期"), dataIndex: "expireAt", render: (v?: string) => (v ? new Date(v).toLocaleString("zh-CN") : "—") },
              {
                title: tr("操作"),
                render: (_, r) =>
                  r.status === "ACTIVE" && (
                    <Button
                      size="small"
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
            onFinish={(v: { code: string; value?: string; expireAt?: string }) =>
              run(() =>
                post<EntityTag[]>(path(), {
                  code: v.code,
                  value: v.value,
                  expireAt: v.expireAt ? new Date(v.expireAt).toISOString() : undefined,
                }),
              )
            }
          >
            <Form.Item name="code" label={tr("打标")} rules={[{ required: true, message: tr("请选择标签") }]}>
              <Select aria-label={tr("标签")} style={{ width: 240 }} options={codes} showSearch />
            </Form.Item>
            <Form.Item name="value" label={tr("值")}>
              <Input aria-label={tr("标签值")} />
            </Form.Item>
            <Form.Item name="expireAt" label={tr("到期（商品标）")}>
              <Input aria-label={tr("到期时间")} type="datetime-local" />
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
              <Select aria-label={tr("批量实体类型")} style={{ width: 120 }} options={options(["PRODUCT", "OFFER"])} />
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
              <Input aria-label={tr("批量值")} />
            </Form.Item>
          </Space>
          <Form.Item name="ids" label={tr("ID（逗号或换行分隔）")} rules={[{ required: true, message: tr("请输入 ID") }]}>
            <Input.TextArea aria-label={tr("批量 ID")} rows={3} />
          </Form.Item>
          <Button htmlType="submit">{tr("批量打标")}</Button>
        </Form>
      </Card>
      <Card size="small" title={tr("offer 上买家可选属性（如礼品装箱单）")}>
        <Form
          layout="inline"
          onFinish={async (v: { offerId: string; code: string; values: string; required?: boolean }) => {
            try {
              await request(`${base}/offers/${encodeURIComponent(v.offerId)}/attr-options`, {
                method: "PUT",
                body: {
                  options: [
                    { code: v.code, values: v.values.split(/[\s,]+/).filter(Boolean), required: !!v.required },
                  ],
                },
              });
              message.success(tr("已保存"));
            } catch (e) {
              message.error(errorMessage(e, tr("操作失败")));
            }
          }}
        >
          <Form.Item name="offerId" label="offer ID" rules={[{ required: true, message: tr("请输入") }]}>
            <Input aria-label={tr("可选属性 offer")} />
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
          <Form.Item name="values" label={tr("可选值")} rules={[{ required: true, message: tr("请输入") }]}>
            <Input aria-label={tr("可选值列表")} placeholder="STANDARD,GIFT" />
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
  const split = (t?: string) => (t ?? "").split(/[\s,]+/).filter(Boolean);
  return (
    <Space direction="vertical" style={{ width: "100%" }} size="middle">
      <Typography.Text type="secondary">
        {tr("规则把平台标打在产品上（对其全部 offer 生效），每小时全量扫描；不再命中或停用后撤掉规则打的标。运营手工打的同一标签不覆盖。")}</Typography.Text>
      <Table<TagRule>
        rowKey="ruleId"
        size="small"
        loading={rules.isPending}
        pagination={false}
        dataSource={rules.data}
        columns={[
          { title: tr("标签"), dataIndex: "code", render: (c: string) => <code>{c}</code> },
          { title: tr("类目"), render: (_, r) => (r.condition?.categoryIds ?? []).join("、") || "—" },
          { title: tr("品牌"), render: (_, r) => (r.condition?.brandIds ?? []).join("、") || "—" },
          { title: tr("合规属性"), render: (_, r) => (r.condition?.compliance ?? []).join("、") || "—" },
          { title: tr("启用"), dataIndex: "enabled", render: (v: boolean) => (v ? tr("是") : tr("否")) },
          {
            title: tr("操作"),
            render: (_, r) => (
              <Button
                size="small"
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
      <Form
        layout="inline"
        onFinish={async (v: { code: string; categoryIds?: string; brandIds?: string; compliance?: string[] }) => {
          try {
            await post("/rules", {
              code: v.code,
              enabled: true,
              condition: { categoryIds: split(v.categoryIds), brandIds: split(v.brandIds), compliance: v.compliance ?? [] },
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
        <Form.Item name="categoryIds" label={tr("类目 ID（含子类目）")}>
          <Input aria-label={tr("规则类目")} />
        </Form.Item>
        <Form.Item name="brandIds" label={tr("品牌 ID")}>
          <Input aria-label={tr("规则品牌")} />
        </Form.Item>
        <Form.Item name="compliance" label={tr("合规属性")}>
          <Select
            aria-label={tr("规则合规属性")}
            mode="multiple"
            style={{ width: 220 }}
            options={options(["HAZMAT", "LITHIUM_BATTERY", "PROP65", "CHILDREN"])}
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
    </Space>
  );
}

/** 标签与扩展属性（管理后台 #22，专题“模型扩展与打标”）：定义与能力双人复核、实例打标与批量、规则打标。 */
export function TagsPage() {
  const session = useStaffSession();
  const perms = session.data?.permissions ?? [];
  const has = (p: string) => perms.includes(p) || perms.includes("*");
  return (
    <Card title={tr("标签与扩展属性")}>
      <Tabs
        items={[
          { key: "defs", label: tr("定义"), children: <DefinitionsTab /> },
          ...(has("ext:tag") ? [{ key: "instances", label: tr("打标"), children: <InstancesTab /> }] : []),
          ...(has("ext:definition") ? [{ key: "rules", label: tr("规则打标"), children: <RulesTab /> }] : []),
        ]}
      />
    </Card>
  );
}
