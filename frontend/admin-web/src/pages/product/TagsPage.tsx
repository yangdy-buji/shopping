import { useQuery, useQueryClient } from "@tanstack/react-query";
import { type AdminComponents, errorMessage, request } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Checkbox, Form, Input, Modal, Select, Space, Table, Tabs, Tag, Typography } from "antd";
import { useState } from "react";
import { useStaffSession } from "../../session";

type S = AdminComponents["schemas"];
export type TagDefinition = S["TagDefinitionItem"];
type EntityTag = S["EntityTagItem"];
type TagRule = S["TagRuleItem"];

const base = "/api/admin/v1/tags";
const post = <T,>(path: string, body?: unknown) => request<T>(`${base}${path}`, { method: "POST", body: body ?? {} });

const STATUS: Record<string, { label: string; color: string }> = {
  DRAFT: { label: "草稿", color: "default" },
  ACTIVE: { label: "启用", color: "green" },
  DEPRECATED: { label: "已废弃（存量生效）", color: "orange" },
  RETIRED: { label: "已退役", color: "red" },
};
const CAPABILITY: Record<string, string> = {
  SEARCHABLE: "不可搜索",
  CARTABLE: "不可加购",
  BUYABLE: "不可售",
  SHOW_PRICE: "隐藏价格",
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
  const act = async (work: () => Promise<unknown>, done = "已保存") => {
    try {
      await work();
      message.success(done);
      qc.invalidateQueries({ queryKey: ["tag-definitions"] });
      return true;
    } catch (e) {
      message.error(errorMessage(e, "操作失败"));
      return false;
    }
  };
  const step = (r: TagDefinition, path: string) =>
    act(() => post(`/definitions/${encodeURIComponent(r.code!)}${path}`, { expectedVersion: r.version }));

  return (
    <>
      {canEdit && (
        <Button type="primary" style={{ marginBottom: 12 }} onClick={() => setCreating(true)}>
          新建定义
        </Button>
      )}
      <Table<TagDefinition>
        rowKey="code"
        size="small"
        loading={list.isPending}
        dataSource={list.data}
        pagination={false}
        columns={[
          { title: "编码", dataIndex: "code", render: (c: string) => <code>{c}</code> },
          { title: "类别", dataIndex: "kind" },
          { title: "值类型", dataIndex: "valueType" },
          { title: "适用实体", dataIndex: "targets", render: (t: string[]) => (t ?? []).join("、") },
          { title: "传播", dataIndex: "propagate", render: (t: string[]) => (t ?? []).join(" → ") || "—" },
          {
            title: "能力影响",
            render: (_, r) => (
              <Space direction="vertical" size={0}>
                <span>{capsText(r.capabilities)}</span>
                {r.pendingCapabilities && <Tag color="gold">待复核：{capsText(r.pendingCapabilities)}</Tag>}
              </Space>
            ),
          },
          {
            title: "状态",
            dataIndex: "status",
            render: (s: string) => <Tag color={STATUS[s]?.color}>{STATUS[s]?.label ?? s}</Tag>,
          },
          {
            title: "操作",
            render: (_, r) =>
              canEdit && (
                <Space wrap>
                  {r.status === "DRAFT" && (
                    <Button
                      size="small"
                      disabled={Object.keys(r.capabilities ?? {}).length > 0 && r.createdBy === me}
                      title="带能力影响的定义须由另一人启用"
                      onClick={() => step(r, "/activate")}
                    >
                      启用
                    </Button>
                  )}
                  {r.status === "ACTIVE" && !r.pendingCapabilities && (
                    <Button size="small" onClick={() => setProposing(r)}>
                      改能力
                    </Button>
                  )}
                  {r.pendingCapabilities && (
                    <>
                      <Button
                        size="small"
                        type="primary"
                        disabled={r.pendingBy === me}
                        title="提交人不能复核自己的变更"
                        onClick={() => step(r, "/capabilities/approve")}
                      >
                        复核通过
                      </Button>
                      <Button size="small" onClick={() => step(r, "/capabilities/reject")}>
                        驳回
                      </Button>
                    </>
                  )}
                  {r.status === "ACTIVE" && (
                    <Button size="small" danger onClick={() => step(r, "/deprecate")}>
                      废弃
                    </Button>
                  )}
                  {r.status === "DEPRECATED" && (
                    <Button size="small" danger onClick={() => step(r, "/retire")}>
                      退役
                    </Button>
                  )}
                </Space>
              ),
          },
        ]}
      />
      <Modal title="新建定义（草稿）" open={creating} footer={null} destroyOnHidden onCancel={() => setCreating(false)}>
        <Form<DefineForm>
          layout="vertical"
          initialValues={{ kind: "TAG", valueType: "BOOL", writableBy: ["OPS"] }}
          onFinish={async (v) => {
            if (await act(() => post("/definitions", toDefineRequest(v)))) {
              setCreating(false);
            }
          }}
        >
          <Form.Item name="code" label="编码（plat.xxx）" rules={[{ required: true, message: "请输入编码" }]}>
            <Input aria-label="编码" placeholder="plat.some_tag" />
          </Form.Item>
          <Space>
            <Form.Item name="kind" label="类别">
              <Select aria-label="类别" style={{ width: 140 }} options={options(["TAG", "ATTRIBUTE"])} />
            </Form.Item>
            <Form.Item name="valueType" label="值类型">
              <Select
                aria-label="值类型"
                style={{ width: 140 }}
                options={options(["BOOL", "ENUM", "STRING", "NUMBER", "JSON"])}
              />
            </Form.Item>
          </Space>
          <Form.Item noStyle shouldUpdate={(a, b) => a.valueType !== b.valueType}>
            {({ getFieldValue }) =>
              getFieldValue("valueType") === "ENUM" && (
                <Form.Item name="enumText" label="可选值（每行 值|展示名）" rules={[{ required: true, message: "请填写可选值" }]}>
                  <Input.TextArea aria-label="可选值" rows={3} />
                </Form.Item>
              )
            }
          </Form.Item>
          <Form.Item name="targets" label="适用实体" rules={[{ required: true, message: "请选择适用实体" }]}>
            <Select aria-label="适用实体" mode="multiple" options={options(TARGETS)} />
          </Form.Item>
          <Form.Item name="writableBy" label="写入方" rules={[{ required: true, message: "请选择写入方" }]}>
            <Select aria-label="写入方" mode="multiple" options={options(["OPS", "SYSTEM", "BUYER"])} />
          </Form.Item>
          <Form.Item name="propagate" label="传播链">
            <Select aria-label="传播链" mode="multiple" options={options(PROPAGATE)} />
          </Form.Item>
          <Form.Item name="capabilities" label="能力影响（启用须另一人）">
            <Select
              aria-label="能力影响"
              mode="multiple"
              options={Object.entries(CAPABILITY).map(([value, label]) => ({ value, label }))}
            />
          </Form.Item>
          <Space>
            <Form.Item name="buyerVisible" valuePropName="checked">
              <Checkbox>买家可见</Checkbox>
            </Form.Item>
            <Form.Item name="requiredOnPurchase" valuePropName="checked">
              <Checkbox>下单必选</Checkbox>
            </Form.Item>
          </Space>
          <Button type="primary" htmlType="submit">
            保存草稿
          </Button>
        </Form>
      </Modal>
      <Modal
        title={`改能力：${proposing?.code ?? ""}`}
        open={!!proposing}
        footer={null}
        destroyOnHidden
        onCancel={() => setProposing(undefined)}
      >
        <Alert type="info" showIcon style={{ marginBottom: 12 }} message="提交后要另一人复核，通过后持有该标签的商品重算能力。" />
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
          <Form.Item name="capabilities" label="能力影响">
            <Select
              aria-label="新能力"
              mode="multiple"
              options={Object.entries(CAPABILITY).map(([value, label]) => ({ value, label }))}
            />
          </Form.Item>
          <Button type="primary" htmlType="submit">
            提交复核
          </Button>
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
      message.error(errorMessage(e, "查询失败"));
    }
  };
  const run = async (work: () => Promise<EntityTag[]>) => {
    try {
      setRows(await work());
      message.success("已保存");
    } catch (e) {
      message.error(errorMessage(e, "操作失败"));
    }
  };
  return (
    <Space direction="vertical" style={{ width: "100%" }} size="middle">
      <Form layout="inline" initialValues={{ entityType: "OFFER" }} onFinish={load}>
        <Form.Item name="entityType" label="实体">
          <Select aria-label="实体类型" style={{ width: 160 }} options={options(ENTITY_TYPES)} />
        </Form.Item>
        <Form.Item name="entityId" label="ID / 单号" rules={[{ required: true, message: "请输入" }]}>
          <Input aria-label="实体 ID" style={{ width: 240 }} />
        </Form.Item>
        <Button htmlType="submit">查询</Button>
      </Form>
      {target && (
        <>
          <Table<EntityTag>
            rowKey="code"
            size="small"
            pagination={false}
            dataSource={rows}
            columns={[
              { title: "标签", dataIndex: "code", render: (c: string) => <code>{c}</code> },
              { title: "值", dataIndex: "value", render: (v: string) => v || "—" },
              { title: "来源", dataIndex: "source" },
              { title: "状态", dataIndex: "status" },
              { title: "到期", dataIndex: "expireAt", render: (v?: string) => (v ? new Date(v).toLocaleString("zh-CN") : "—") },
              {
                title: "操作",
                render: (_, r) =>
                  r.status === "ACTIVE" && (
                    <Button
                      size="small"
                      danger
                      onClick={() =>
                        run(() => request<EntityTag[]>(`${base}${path()}/${encodeURIComponent(r.code!)}`, { method: "DELETE" }))
                      }
                    >
                      撤标
                    </Button>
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
            <Form.Item name="code" label="打标" rules={[{ required: true, message: "请选择标签" }]}>
              <Select aria-label="标签" style={{ width: 240 }} options={codes} showSearch />
            </Form.Item>
            <Form.Item name="value" label="值">
              <Input aria-label="标签值" />
            </Form.Item>
            <Form.Item name="expireAt" label="到期（商品标）">
              <Input aria-label="到期时间" type="datetime-local" />
            </Form.Item>
            <Button type="primary" htmlType="submit">
              打标
            </Button>
          </Form>
        </>
      )}
      <Card size="small" title="批量打标（商品与 offer，一次最多 500 个）">
        <Form
          layout="vertical"
          initialValues={{ entityType: "OFFER" }}
          onFinish={async (v: { entityType: string; ids: string; code: string; value?: string }) => {
            try {
              const r = await post<S["BatchTagResponse"]>("/batch", {
                batchNo: crypto.randomUUID(),
                entityType: v.entityType,
                entityIds: v.ids.split(/[\s,]+/).filter(Boolean),
                code: v.code,
                value: v.value,
              });
              message.success(`成功 ${r.succeeded} 个，失败 ${r.failed} 个`);
            } catch (e) {
              message.error(errorMessage(e, "操作失败"));
            }
          }}
        >
          <Space wrap>
            <Form.Item name="entityType" label="实体">
              <Select aria-label="批量实体类型" style={{ width: 120 }} options={options(["PRODUCT", "OFFER"])} />
            </Form.Item>
            <Form.Item name="code" label="标签" rules={[{ required: true, message: "请选择标签" }]}>
              <Select
                aria-label="批量标签"
                style={{ width: 240 }}
                showSearch
                options={(defs.data ?? [])
                  .filter((d) => d.status === "ACTIVE")
                  .map((d) => ({ value: d.code!, label: d.code! }))}
              />
            </Form.Item>
            <Form.Item name="value" label="值">
              <Input aria-label="批量值" />
            </Form.Item>
          </Space>
          <Form.Item name="ids" label="ID（逗号或换行分隔）" rules={[{ required: true, message: "请输入 ID" }]}>
            <Input.TextArea aria-label="批量 ID" rows={3} />
          </Form.Item>
          <Button htmlType="submit">批量打标</Button>
        </Form>
      </Card>
      <Card size="small" title="offer 上买家可选属性（如礼品装箱单）">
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
              message.success("已保存");
            } catch (e) {
              message.error(errorMessage(e, "操作失败"));
            }
          }}
        >
          <Form.Item name="offerId" label="offer ID" rules={[{ required: true, message: "请输入" }]}>
            <Input aria-label="可选属性 offer" />
          </Form.Item>
          <Form.Item name="code" label="属性" rules={[{ required: true, message: "请选择" }]}>
            <Select
              aria-label="可选属性"
              style={{ width: 200 }}
              options={(defs.data ?? [])
                .filter((d) => d.status === "ACTIVE" && (d.targets ?? []).includes("CART_ITEM"))
                .map((d) => ({ value: d.code!, label: d.code! }))}
            />
          </Form.Item>
          <Form.Item name="values" label="可选值" rules={[{ required: true, message: "请输入" }]}>
            <Input aria-label="可选值列表" placeholder="STANDARD,GIFT" />
          </Form.Item>
          <Form.Item name="required" valuePropName="checked">
            <Checkbox>必选</Checkbox>
          </Form.Item>
          <Button htmlType="submit">保存</Button>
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
        规则把平台标打在产品上（对其全部 offer 生效），每小时全量扫描；不再命中或停用后撤掉规则打的标。运营手工打的同一标签不覆盖。
      </Typography.Text>
      <Table<TagRule>
        rowKey="ruleId"
        size="small"
        loading={rules.isPending}
        pagination={false}
        dataSource={rules.data}
        columns={[
          { title: "标签", dataIndex: "code", render: (c: string) => <code>{c}</code> },
          { title: "类目", render: (_, r) => (r.condition?.categoryIds ?? []).join("、") || "—" },
          { title: "品牌", render: (_, r) => (r.condition?.brandIds ?? []).join("、") || "—" },
          { title: "合规属性", render: (_, r) => (r.condition?.compliance ?? []).join("、") || "—" },
          { title: "启用", dataIndex: "enabled", render: (v: boolean) => (v ? "是" : "否") },
          {
            title: "操作",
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
                    message.error(errorMessage(e, "操作失败"));
                  }
                }}
              >
                {r.enabled ? "停用" : "启用"}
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
            message.success("已保存");
            qc.invalidateQueries({ queryKey: ["tag-rules"] });
          } catch (e) {
            message.error(errorMessage(e, "操作失败"));
          }
        }}
      >
        <Form.Item name="code" label="标签" rules={[{ required: true, message: "请选择标签" }]}>
          <Select
            aria-label="规则标签"
            style={{ width: 220 }}
            options={(defs.data ?? [])
              .filter((d) => d.status === "ACTIVE" && (d.targets ?? []).includes("PRODUCT"))
              .map((d) => ({ value: d.code!, label: d.code! }))}
          />
        </Form.Item>
        <Form.Item name="categoryIds" label="类目 ID（含子类目）">
          <Input aria-label="规则类目" />
        </Form.Item>
        <Form.Item name="brandIds" label="品牌 ID">
          <Input aria-label="规则品牌" />
        </Form.Item>
        <Form.Item name="compliance" label="合规属性">
          <Select
            aria-label="规则合规属性"
            mode="multiple"
            style={{ width: 220 }}
            options={options(["HAZMAT", "LITHIUM_BATTERY", "PROP65", "CHILDREN"])}
          />
        </Form.Item>
        <Button type="primary" htmlType="submit">
          新增规则
        </Button>
        <Button
          style={{ marginLeft: 8 }}
          onClick={async () => {
            try {
              const r = await post<S["ApplyTagRulesResponse"]>("/rules/apply");
              message.success(`变更 ${r.changed} 个实例`);
            } catch (e) {
              message.error(errorMessage(e, "操作失败"));
            }
          }}
        >
          立即执行
        </Button>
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
    <Card title="标签与扩展属性">
      <Tabs
        items={[
          { key: "defs", label: "定义", children: <DefinitionsTab /> },
          ...(has("ext:tag") ? [{ key: "instances", label: "打标", children: <InstancesTab /> }] : []),
          ...(has("ext:definition") ? [{ key: "rules", label: "规则打标", children: <RulesTab /> }] : []),
        ]}
      />
    </Card>
  );
}
