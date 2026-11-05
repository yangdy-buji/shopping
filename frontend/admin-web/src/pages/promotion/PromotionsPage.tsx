import { useQuery, useQueryClient } from "@tanstack/react-query";
import { App, Button, Card, Descriptions, Form, Input, Modal, Select, Space, Table, Tabs, Tag } from "antd";
import { useState } from "react";
import { CouponsTab } from "./CouponsTab";
import { TemplatesTab } from "./TemplatesTab";
import {
  PROMOTION_STATUS,
  PROMOTION_TYPE,
  describePromotion,
  errorText,
  money,
  promotionApi,
  toIso,
  toLocal,
  usd,
  type PromotionItem,
  type PromotionRequest,
  type Stats,
} from "./promotionApi";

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
};

/** 表单 → 接口请求（金额字符串、时间转 ISO）。 */
export function toPromotionRequest(v: FormValues): PromotionRequest {
  return {
    type: v.type,
    name: v.name,
    tiers: v.type === "ORDER_THRESHOLD" ? (v.tiers ?? []).map((t) => ({ threshold: usd(t.threshold), discount: usd(t.discount) })) : undefined,
    freeShippingThreshold: v.type === "FREE_SHIPPING" ? usd(v.freeShippingThreshold ?? "0") : undefined,
    startAt: toIso(v.startAt),
    endAt: toIso(v.endAt),
    budget: usd(v.budget),
    bearer: v.bearer,
    includeSalePrice: v.includeSalePrice !== false,
    // 标签圈品（ScopeRule.tagCodes，专题“模型扩展与打标”§6）；不选不限范围
    scope: v.tagCodes && v.tagCodes.length > 0 ? { tagCodes: v.tagCodes } : undefined,
  };
}

/** 状态迁移按钮：草稿 / 已暂停可上线，进行中 / 未开始可暂停，未结束的可结束。 */
export function promotionActions(status?: string): { status: string; label: string }[] {
  const out: { status: string; label: string }[] = [];
  if (status === "DRAFT" || status === "PAUSED") out.push({ status: "ACTIVE", label: "上线" });
  if (status === "ACTIVE" || status === "SCHEDULED") out.push({ status: "PAUSED", label: "暂停" });
  if (status !== "ENDED") out.push({ status: "ENDED", label: "结束" });
  return out;
}

function PromotionsTab() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [page, setPage] = useState(1);
  const [editing, setEditing] = useState<PromotionItem | "new">();
  const [stats, setStats] = useState<{ name: string; data: Stats }>();
  const list = useQuery({ queryKey: ["promotions", page], queryFn: () => promotionApi.promotions(page) });
  const refresh = () => qc.invalidateQueries({ queryKey: ["promotions"] });

  const change = (p: PromotionItem, status: string, label: string) =>
    modal.confirm({
      title: `${label}活动「${p.name}」？`,
      onOk: async () => {
        try {
          await promotionApi.promotionStatus(p.id!, status);
          message.success(`已${label}`);
          refresh();
        } catch (e) {
          message.error(errorText(e, "操作失败"));
        }
      },
    });

  const showStats = async (p: PromotionItem) => {
    try {
      setStats({ name: p.name ?? "", data: await promotionApi.stats("PROMOTION", p.id!) });
    } catch (e) {
      message.error(errorText(e, "加载失败"));
    }
  };

  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <Button type="primary" onClick={() => setEditing("new")}>
          新建活动
        </Button>
      </Space>
      <Table<PromotionItem>
        rowKey="id"
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={{ current: page, total: list.data?.total, pageSize: 20, onChange: setPage }}
        columns={[
          { title: "名称", dataIndex: "name" },
          { title: "类型", dataIndex: "type", render: (v: string) => PROMOTION_TYPE[v] ?? v },
          { title: "规则", render: (_, p) => describePromotion(p) },
          {
            title: "时间",
            render: (_, p) => `${p.startAt ? new Date(p.startAt).toLocaleString() : ""} — ${p.endAt ? new Date(p.endAt).toLocaleString() : "长期"}`,
          },
          { title: "预算", render: (_, p) => (p.budget ? `${money(p.budgetUsed)} / ${money(p.budget)}` : "不限") },
          {
            title: "状态",
            dataIndex: "status",
            render: (v: string) => <Tag color={PROMOTION_STATUS[v]?.color}>{PROMOTION_STATUS[v]?.text ?? v}</Tag>,
          },
          {
            title: "操作",
            render: (_, p) => (
              <Space size={4} wrap>
                {(p.status === "DRAFT" || p.status === "PAUSED") && (
                  <Button size="small" onClick={() => setEditing(p)}>
                    编辑
                  </Button>
                )}
                {promotionActions(p.status).map((a) => (
                  <Button key={a.status} size="small" onClick={() => change(p, a.status, a.label)}>
                    {a.label}
                  </Button>
                ))}
                <Button size="small" type="link" onClick={() => showStats(p)}>
                  数据
                </Button>
              </Space>
            ),
          },
        ]}
      />
      {editing && (
        <PromotionModal
          initial={editing === "new" ? undefined : editing}
          onClose={() => setEditing(undefined)}
          onSaved={() => {
            setEditing(undefined);
            refresh();
          }}
        />
      )}
      <Modal open={!!stats} title={`活动数据：${stats?.name ?? ""}`} footer={null} onCancel={() => setStats(undefined)}>
        {stats && (
          <Descriptions column={1} size="small">
            <Descriptions.Item label="使用订单数">{stats.data.ordersUsed}</Descriptions.Item>
            <Descriptions.Item label="优惠总额">{money(stats.data.discountTotal)}</Descriptions.Item>
            <Descriptions.Item label="净优惠（扣除已退分摊）">{money(stats.data.netDiscount)}</Descriptions.Item>
            <Descriptions.Item label="退款占比">{stats.data.refundRate}</Descriptions.Item>
            <Descriptions.Item label="预算已用">{money(stats.data.budgetUsed)}</Descriptions.Item>
          </Descriptions>
        )}
      </Modal>
    </>
  );
}

function PromotionModal({ initial, onClose, onSaved }: { initial?: PromotionItem; onClose: () => void; onSaved: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<FormValues>();
  const [saving, setSaving] = useState(false);
  const type = Form.useWatch("type", form) ?? initial?.type ?? "ORDER_THRESHOLD";
  const save = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    setSaving(true);
    try {
      await promotionApi.savePromotion(toPromotionRequest(v), initial?.id);
      message.success("已保存");
      onSaved();
    } catch (e) {
      message.error(errorText(e, "保存失败"));
    } finally {
      setSaving(false);
    }
  };
  return (
    <Modal open title={initial ? "编辑活动" : "新建活动"} onCancel={onClose} onOk={save} confirmLoading={saving} width={640}>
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
          startAt: toLocal(initial?.startAt),
          endAt: toLocal(initial?.endAt),
          budget: initial?.budget?.amount,
          bearer: initial?.bearer ?? "PLATFORM",
        }}
      >
        <Form.Item name="type" label="类型" rules={[{ required: true }]}>
          <Select
            aria-label="类型"
            disabled={!!initial}
            options={[
              { value: "ORDER_THRESHOLD", label: "满减" },
              { value: "FREE_SHIPPING", label: "满额包邮" },
            ]}
          />
        </Form.Item>
        <Form.Item name="name" label="名称" rules={[{ required: true, message: "请输入名称" }]}>
          <Input aria-label="名称" maxLength={128} />
        </Form.Item>
        {type === "ORDER_THRESHOLD" ? (
          <Form.List name="tiers">
            {(fields, { add, remove }) => (
              <>
                {fields.map((f, i) => (
                  <Space key={f.key} align="baseline">
                    <Form.Item name={[f.name, "threshold"]} label={i === 0 ? "满（$）" : undefined} rules={[{ required: true, message: "门槛" }]}>
                      <Input aria-label={`门槛${i + 1}`} placeholder="100.00" />
                    </Form.Item>
                    <Form.Item name={[f.name, "discount"]} label={i === 0 ? "减（$）" : undefined} rules={[{ required: true, message: "优惠" }]}>
                      <Input aria-label={`优惠${i + 1}`} placeholder="10.00" />
                    </Form.Item>
                    {fields.length > 1 && (
                      <Button size="small" onClick={() => remove(f.name)}>
                        删除
                      </Button>
                    )}
                  </Space>
                ))}
                {fields.length < 5 && (
                  <Button size="small" onClick={() => add({})} style={{ marginBottom: 12 }}>
                    增加阶梯
                  </Button>
                )}
              </>
            )}
          </Form.List>
        ) : (
          <Form.Item name="freeShippingThreshold" label="包邮门槛（$，按优惠后的商品金额）" rules={[{ required: true, message: "请输入门槛" }]}>
            <Input aria-label="包邮门槛" placeholder="35.00" />
          </Form.Item>
        )}
        <Space>
          <Form.Item name="startAt" label="开始（本地时间）" rules={[{ required: true, message: "请选择开始时间" }]}>
            <Input aria-label="开始时间" type="datetime-local" />
          </Form.Item>
          <Form.Item name="endAt" label="结束（空为长期）">
            <Input aria-label="结束时间" type="datetime-local" />
          </Form.Item>
        </Space>
        <Form.Item name="tagCodes" label="只圈这些标签的商品（空为不限，填写标签编码）">
          <Select aria-label="圈品标签" mode="tags" tokenSeparators={[","]} placeholder="plat.oversize" />
        </Form.Item>
        <Space>
          <Form.Item name="bearer" label="出资方">
            <Select
              aria-label="出资方"
              style={{ width: 200 }}
              options={[
                { value: "PLATFORM", label: "平台（带资，须设预算）" },
                { value: "SELLER", label: "卖家（不带资）" },
              ]}
            />
          </Form.Item>
          <Form.Item name="budget" label="预算（$）">
            <Input aria-label="预算" placeholder="1000.00" />
          </Form.Item>
        </Space>
      </Form>
    </Modal>
  );
}

/** 营销中心（管理后台“营销中心”一期：满减与包邮活动、券模板与发券、优惠码、券查询与作废）。买赠随后续迭代。 */
export function PromotionsPage() {
  return (
    <Card title="营销活动与券">
      <Tabs
        items={[
          { key: "promotions", label: "满减与包邮", children: <PromotionsTab /> },
          { key: "templates", label: "券模板与发券", children: <TemplatesTab /> },
          { key: "coupons", label: "券查询", children: <CouponsTab /> },
        ]}
      />
    </Card>
  );
}

