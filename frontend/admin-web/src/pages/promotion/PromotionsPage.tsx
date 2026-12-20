import { currencySymbol, siteCurrency, useChinaSite } from "../../site";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { App, Card, Collapse, Descriptions, Form, Input, Modal, Select, Space, Table, Tabs, Tag, TreeSelect } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import { catalogApi, offerApi } from "../../api";
import { leafTreeData } from "../product/CategoriesPage";
import { CouponsTab } from "./CouponsTab";
import { TemplatesTab, type CreateProps } from "./TemplatesTab";
import {
  PROMOTION_STATUS,
  PROMOTION_TYPE,
  describePromotion,
  errorText,
  money,
  promotionApi,
  toIso,
  toLocal,
  toMoney,
  type PromotionItem,
  type PromotionRequest,
  type Stats,
} from "./promotionApi";
import { t as tr } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

type TierRow = { threshold?: string; discount?: string };
type FormValues = {
  type: string;
  name: string;
  tiers?: TierRow[];
  freeShippingThreshold?: string;
  startAt?: string;
  endAt?: string;
  budget?: string;
  bearer: string;
  includeSalePrice?: boolean;
  tagCodes?: string[];
  productIds?: string[];
  categoryIds?: string[];
};

/** 表单 → 接口请求（金额字符串、时间转 ISO）；金额币种按站点（china 缺省美国站，同运费模板 toRules）。 */
export function toPromotionRequest(v: FormValues, china = false): PromotionRequest {
  const money = (amount?: string | null) => toMoney(amount, siteCurrency(china));
  return {
    type: v.type,
    name: v.name,
    tiers: v.type === "ORDER_THRESHOLD" ? (v.tiers ?? []).map((t) => ({ threshold: money(t.threshold), discount: money(t.discount) })) : undefined,
    freeShippingThreshold: v.type === "FREE_SHIPPING" ? money(v.freeShippingThreshold ?? "0") : undefined,
    startAt: toIso(v.startAt),
    endAt: toIso(v.endAt),
    budget: money(v.budget),
    bearer: v.bearer,
    includeSalePrice: v.includeSalePrice !== false,
    // 圈品：按商品、类目（后台验收 2026-12-18 D5），标签（ScopeRule.tagCodes，专题“模型扩展与打标”§6）作为高级选项；都不选不限范围
    scope: toScope(v),
  };
}

function toScope(v: FormValues): PromotionRequest["scope"] {
  const nonEmpty = (a?: string[]) => (a && a.length > 0 ? a : undefined);
  const scope = { productIds: nonEmpty(v.productIds), categoryIds: nonEmpty(v.categoryIds), tagCodes: nonEmpty(v.tagCodes) };
  return scope.productIds || scope.categoryIds || scope.tagCodes ? scope : undefined;
}

/** 按商品标题 / SKU 搜索后选择，值是产品 id（同一产品的各规格一起参加）。已选但不在搜索结果里的显示 id。 */
export function ProductScopeSelect({ value, onChange }: { value?: string[]; onChange?: (v: string[]) => void }) {
  const [keyword, setKeyword] = useState<string>();
  const found = useQuery({
    queryKey: ["promo-scope-products", keyword],
    queryFn: () => offerApi.list({ keyword, page: 1 }),
    enabled: !!keyword,
    meta: { silentError: true },
  });
  const options = new Map<string, string>();
  for (const o of found.data?.items ?? []) if (o.productId && !options.has(o.productId)) options.set(o.productId, o.title ?? o.productId);
  for (const id of value ?? []) if (!options.has(id)) options.set(id, tr("产品 {{id}}", { id }));
  return (
    <Select
      mode="multiple"
      aria-label={tr("圈选商品")}
      showSearch
      filterOption={false}
      onSearch={(v) => setKeyword(v.trim() || undefined)}
      loading={found.isFetching}
      placeholder={tr("输入标题或 SKU 搜索")}
      value={value}
      onChange={onChange}
      options={[...options].map(([id, title]) => ({ value: id, label: title }))}
    />
  );
}

function CategoryScopeSelect({ value, onChange }: { value?: string[]; onChange?: (v: string[]) => void }) {
  const cats = useQuery({ queryKey: ["categories"], queryFn: catalogApi.categories, meta: { silentError: true } });
  return (
    <TreeSelect
      multiple
      aria-label={tr("圈选类目")}
      treeData={leafTreeData(cats.data)}
      showSearch
      treeNodeFilterProp="title"
      placeholder={tr("选择类目（末级）")}
      value={value}
      onChange={onChange}
    />
  );
}

/** 状态迁移按钮：草稿 / 已暂停可上线，进行中 / 未开始可暂停，未结束的可结束。 */
export function promotionActions(status?: string): { status: string; label: string }[] {
  const out: { status: string; label: string }[] = [];
  if (status === "DRAFT" || status === "PAUSED") out.push({ status: "ACTIVE", label: tr("上线") });
  if (status === "ACTIVE" || status === "SCHEDULED") out.push({ status: "PAUSED", label: tr("暂停") });
  if (status !== "ENDED") out.push({ status: "ENDED", label: tr("结束") });
  return out;
}

function PromotionsTab({ creating, onCreated }: CreateProps) {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [page, setPage] = useState(1);
  const [editing, setEditing] = useState<PromotionItem | "new">();
  const [stats, setStats] = useState<{ name: string; data: Stats }>();
  const list = useQuery({ queryKey: ["promotions", page], queryFn: () => promotionApi.promotions(page) });
  const refresh = () => qc.invalidateQueries({ queryKey: ["promotions"] });

  const change = (p: PromotionItem, status: string, label: string) =>
    modal.confirm({
      title: tr("{{label}}活动「{{name}}」？", { label, name: p.name }),
      onOk: async () => {
        try {
          await promotionApi.promotionStatus(p.id!, status);
          message.success(tr("已{{label}}", { label }));
          refresh();
        } catch (e) {
          message.error(errorText(e, tr("操作失败")));
        }
      },
    });

  const showStats = async (p: PromotionItem) => {
    try {
      setStats({ name: p.name ?? "", data: await promotionApi.stats("PROMOTION", p.id!) });
    } catch (e) {
      message.error(errorText(e, tr("加载失败")));
    }
  };

  return (
    <>
      <Table<PromotionItem>
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 360px)" }}
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={{ current: page, total: list.data?.total, pageSize: 20, showTotal: (n) => tr("共 {{n}} 条", { n }), onChange: setPage }}
        columns={[
          { title: tr("名称"), dataIndex: "name" },
          { title: tr("类型"), dataIndex: "type", render: (v: string) => PROMOTION_TYPE[v] ?? v },
          { title: tr("规则"), render: (_, p) => describePromotion(p) },
          {
            title: tr("时间"),
            render: (_, p) => `${p.startAt ? formatSiteTime(p.startAt) : ""} — ${p.endAt ? formatSiteTime(p.endAt) : tr("长期")}`,
          },
          { title: tr("预算"), render: (_, p) => (p.budget ? `${money(p.budgetUsed)} / ${money(p.budget)}` : tr("不限")) },
          {
            title: tr("状态"),
            dataIndex: "status",
            render: (v: string) => <Tag color={PROMOTION_STATUS[v]?.color}>{PROMOTION_STATUS[v]?.text ?? v}</Tag>,
          },
          {
            title: tr("操作"),
            render: (_, p) => (
              <Space size={4} wrap>
                {(p.status === "DRAFT" || p.status === "PAUSED") && (
                  <Button type="link" size="small" onClick={() => setEditing(p)}>
                    {tr("编辑")}</Button>
                )}
                {promotionActions(p.status).map((a) => (
                  <Button key={a.status} type="link" size="small" onClick={() => change(p, a.status, a.label)}>
                    {a.label}
                  </Button>
                ))}
                <Button size="small" type="link" onClick={() => showStats(p)}>
                  {tr("数据")}</Button>
              </Space>
            ),
          },
        ]}
      />
      {(editing || creating) && (
        <PromotionModal
          initial={editing && editing !== "new" ? editing : undefined}
          onClose={() => {
            setEditing(undefined);
            onCreated();
          }}
          onSaved={() => {
            setEditing(undefined);
            onCreated();
            refresh();
          }}
        />
      )}
      <Modal open={!!stats} title={tr("活动数据：{{value}}", { value: stats?.name ?? "" })} footer={null} onCancel={() => setStats(undefined)}>
        {stats && (
          <Descriptions column={1} size="small">
            <Descriptions.Item label={tr("使用订单数")}>{stats.data.ordersUsed}</Descriptions.Item>
            <Descriptions.Item label={tr("优惠总额")}>{money(stats.data.discountTotal)}</Descriptions.Item>
            <Descriptions.Item label={tr("净优惠（扣除已退分摊）")}>{money(stats.data.netDiscount)}</Descriptions.Item>
            <Descriptions.Item label={tr("退款占比")}>{stats.data.refundRate}</Descriptions.Item>
            <Descriptions.Item label={tr("预算已用")}>{money(stats.data.budgetUsed)}</Descriptions.Item>
          </Descriptions>
        )}
      </Modal>
    </>
  );
}

function PromotionModal({ initial, onClose, onSaved }: { initial?: PromotionItem; onClose: () => void; onSaved: () => void }) {
  const china = useChinaSite();
  const sym = currencySymbol(china);
  const { message } = App.useApp();
  const [form] = Form.useForm<FormValues>();
  const [saving, setSaving] = useState(false);
  const type = Form.useWatch("type", form) ?? initial?.type ?? "ORDER_THRESHOLD";
  const bearer = Form.useWatch("bearer", form) ?? initial?.bearer ?? "PLATFORM";
  const save = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    setSaving(true);
    try {
      await promotionApi.savePromotion(toPromotionRequest(v, china), initial?.id);
      message.success(tr("已保存"));
      onSaved();
    } catch (e) {
      message.error(errorText(e, tr("保存失败")));
    } finally {
      setSaving(false);
    }
  };
  return (
    <Modal open title={initial ? tr("编辑活动") : tr("新建活动")} onCancel={onClose} onOk={save} confirmLoading={saving} width={640}>
      <Form<FormValues>
        form={form}
        layout="vertical"
        initialValues={{
          type: initial?.type ?? "ORDER_THRESHOLD",
          name: initial?.name,
          tiers: initial?.tiers?.length
            ? initial.tiers.map((t) => ({ threshold: t.threshold?.amount, discount: t.discount?.amount }))
            : [{ threshold: undefined, discount: undefined }],
          freeShippingThreshold: initial?.freeShippingThreshold?.amount,
          // 新建默认从现在开始（后台验收 2026-12-18）
          startAt: toLocal(initial?.startAt ?? (initial ? undefined : new Date().toISOString())),
          endAt: toLocal(initial?.endAt),
          budget: initial?.budget?.amount,
          bearer: initial?.bearer ?? "PLATFORM",
          productIds: initial?.scope?.productIds,
          categoryIds: initial?.scope?.categoryIds,
          tagCodes: initial?.scope?.tagCodes,
        }}
      >
        <Form.Item name="type" label={tr("类型")} rules={[{ required: true }]}>
          <Select
            aria-label={tr("类型")}
            disabled={!!initial}
            options={[
              { value: "ORDER_THRESHOLD", label: tr("满减") },
              { value: "FREE_SHIPPING", label: tr("满额包邮") },
            ]}
          />
        </Form.Item>
        <Form.Item name="name" label={tr("名称")} rules={[{ required: true, message: tr("请输入名称") }]}>
          <Input aria-label={tr("名称")} maxLength={128} />
        </Form.Item>
        {type === "ORDER_THRESHOLD" ? (
          <Form.List name="tiers">
            {(fields, { add, remove }) => (
              <>
                {fields.map((f, i) => (
                  <Space key={f.key} align="baseline">
                    <Form.Item name={[f.name, "threshold"]} label={i === 0 ? tr("满（{{sym}}）", { sym }) : undefined} rules={[{ required: true, message: tr("请填写满多少金额") }]}>
                      <Input aria-label={tr("门槛{{value}}", { value: i + 1 })} placeholder="100.00" />
                    </Form.Item>
                    <Form.Item name={[f.name, "discount"]} label={i === 0 ? tr("减（{{sym}}）", { sym }) : undefined} rules={[{ required: true, message: tr("请填写减多少金额") }]}>
                      <Input aria-label={tr("优惠{{value}}", { value: i + 1 })} placeholder="10.00" />
                    </Form.Item>
                    {fields.length > 1 && (
                      <Button size="small" onClick={() => remove(f.name)}>
                        {tr("删除")}</Button>
                    )}
                  </Space>
                ))}
                {fields.length < 5 && (
                  <Button size="small" onClick={() => add({})} style={{ marginBottom: 12 }}>
                    {tr("增加阶梯")}</Button>
                )}
              </>
            )}
          </Form.List>
        ) : (
          <Form.Item name="freeShippingThreshold" label={tr("包邮门槛（{{sym}}，按优惠后的商品金额）", { sym })} rules={[{ required: true, message: tr("请输入门槛") }]}>
            <Input aria-label={tr("包邮门槛")} placeholder="35.00" />
          </Form.Item>
        )}
        <Space>
          <Form.Item name="startAt" label={tr("开始（浏览器所在时区）")} rules={[{ required: true, message: tr("请选择开始时间") }]}>
            <Input aria-label={tr("开始时间")} type="datetime-local" />
          </Form.Item>
          <Form.Item name="endAt" label={tr("结束（空为长期）")}>
            <Input aria-label={tr("结束时间")} type="datetime-local" />
          </Form.Item>
        </Space>
        <Form.Item name="productIds" label={tr("只圈这些商品（空为不限）")}>
          <ProductScopeSelect />
        </Form.Item>
        <Form.Item name="categoryIds" label={tr("只圈这些类目（空为不限）")}>
          <CategoryScopeSelect />
        </Form.Item>
        <Collapse
          ghost
          size="small"
          items={[
            {
              key: "tags",
              label: tr("高级：按标签圈品"),
              forceRender: true,
              children: (
                <Form.Item name="tagCodes" label={tr("只圈这些标签的商品（空为不限，填写标签编码）")}>
                  <Select aria-label={tr("圈品标签")} mode="tags" tokenSeparators={[","]} placeholder="plat.oversize" />
                </Form.Item>
              ),
            },
          ]}
        />
        <Space>
          <Form.Item name="bearer" label={tr("出资方")}>
            <Select
              aria-label={tr("出资方")}
              style={{ width: 200 }}
              options={[
                { value: "PLATFORM", label: tr("平台（带资，须设预算）") },
                { value: "SELLER", label: tr("卖家（不带资）") },
              ]}
            />
          </Form.Item>
          {/* 平台出资必须设预算：提交前就提示，不等后端拒绝后弹 toast（后台验收 2026-12-18） */}
          <Form.Item
            name="budget"
            label={tr("预算（{{sym}}）", { sym })}
            rules={bearer === "PLATFORM" ? [{ required: true, message: tr("平台出资须设预算") }] : []}
          >
            <Input aria-label={tr("预算")} placeholder="1000.00" />
          </Form.Item>
        </Space>
      </Form>
    </Modal>
  );
}

/** 营销中心（管理后台“营销中心”一期：满减与包邮活动、券模板与发券、优惠码、券查询与作废）。买赠随后续迭代。 */
export function PromotionsPage() {
  const [active, setActive] = useState("promotions");
  const [creating, setCreating] = useState<string>();
  const done = () => setCreating(undefined);
  const createLabel: Record<string, string> = { promotions: tr("新建活动"), templates: tr("新建券模板") };
  return (
    <Card
      title={tr("营销活动与券")}
      extra={
        createLabel[active] && (
          <Button type="primary" onClick={() => setCreating(active)}>
            {createLabel[active]}
          </Button>
        )
      }
    >
      <Tabs
        activeKey={active}
        onChange={setActive}
        items={[
          { key: "promotions", label: tr("满减与包邮"), children: <PromotionsTab creating={creating === "promotions"} onCreated={done} /> },
          { key: "templates", label: tr("券模板与发券"), children: <TemplatesTab creating={creating === "templates"} onCreated={done} /> },
          { key: "coupons", label: tr("券查询"), children: <CouponsTab /> },
        ]}
      />
    </Card>
  );
}

