import { currencySymbol, siteCurrency, useChinaSite } from "../../site";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { App, Checkbox, Form, Input, InputNumber, Modal, Radio, Select, Space, Table, Tag } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import {
  CODE_STATUS,
  COUPON_TYPE,
  DISTRIBUTION,
  PROMOTION_STATUS,
  describeTemplate,
  errorText,
  money,
  promotionApi,
  toIso,
  toLocal,
  toMoney,
  type CodeBatch,
  type CodeItem,
  type TemplateItem,
  type TemplateRequest,
} from "./promotionApi";
import { ScopeFields, describeScope, scopeFormValues, toScope, type ScopeFormValues } from "./ScopeFields";
import { t as tr } from "../../i18n";

type FormValues = ScopeFormValues & {
  name: string;
  type: string;
  faceValue?: string;
  percentOff?: string;
  maxDiscount?: string;
  threshold?: string;
  validityType: string;
  validDays?: number;
  validFrom?: string;
  validTo?: string;
  totalQuantity?: number;
  perUserLimit?: number;
  distribution: string;
  newBuyerOnly?: boolean;
  stackWithThreshold?: boolean;
  returnOnRefund?: boolean;
  budget?: string;
  bearer: string;
  crossSeller?: boolean;
};

/** 表单 → 接口请求。接口按整份覆盖，表单里没有的字段（用途、规则版本、部分范围条件）从编辑前的模板带回。 */
export function toTemplateRequest(v: FormValues, china = false, initial?: TemplateItem): TemplateRequest {
  // 金额币种按站点（china 缺省美国站，同运费模板 toRules）
  const money = (amount?: string | null) => toMoney(amount, siteCurrency(china));
  return {
    name: v.name,
    type: v.type,
    purpose: initial?.purpose,
    termsVersion: initial?.termsVersion,
    scope: toScope(v, initial?.scope),
    faceValue: v.type === "PERCENT_OFF" ? undefined : money(v.faceValue),
    percentOff: v.type === "PERCENT_OFF" ? v.percentOff : undefined,
    maxDiscount: v.type === "PERCENT_OFF" ? money(v.maxDiscount) : undefined,
    threshold: money(v.threshold),
    validityType: v.validityType,
    validDays: v.validityType === "RELATIVE" ? v.validDays : undefined,
    validFrom: v.validityType === "FIXED" ? toIso(v.validFrom) : undefined,
    validTo: v.validityType === "FIXED" ? toIso(v.validTo) : undefined,
    totalQuantity: v.totalQuantity ?? undefined,
    perUserLimit: v.perUserLimit ?? 1,
    distribution: v.distribution,
    newBuyerOnly: !!v.newBuyerOnly,
    stackWithThreshold: v.stackWithThreshold !== false,
    returnOnRefund: v.returnOnRefund !== false,
    budget: money(v.budget),
    bearer: v.bearer,
    crossSeller: !!v.crossSeller && v.bearer === "PLATFORM" && v.type !== "SHIPPING_OFF",
  };
}

/** 新建入口在页头（卡片 extra），由营销中心页传入是否打开新建弹窗。 */
export interface CreateProps {
  creating: boolean;
  onCreated: () => void;
}

/** 模板状态迁移：草稿 / 已暂停可上线，上线可暂停，未结束可结束。 */
export function templateActions(status?: string): { status: string; label: string }[] {
  const out: { status: string; label: string }[] = [];
  if (status === "DRAFT" || status === "PAUSED") out.push({ status: "ACTIVE", label: tr("上线") });
  if (status === "ACTIVE") out.push({ status: "PAUSED", label: tr("暂停") });
  if (status !== "ENDED") out.push({ status: "ENDED", label: tr("结束") });
  return out;
}

/** 券模板（含运费券）、发券（名单批量或客服单张补发）与优惠码（通用码 / 一次性码批量生成、下载、停用）。 */
export function TemplatesTab({ creating, onCreated }: CreateProps) {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const [page, setPage] = useState(1);
  const [editing, setEditing] = useState<TemplateItem | "new">();
  const [issuing, setIssuing] = useState<TemplateItem>();
  const [codes, setCodes] = useState<TemplateItem>();
  const list = useQuery({ queryKey: ["coupon-templates", page], queryFn: () => promotionApi.templates(page) });
  const refresh = () => qc.invalidateQueries({ queryKey: ["coupon-templates"] });

  const change = (t: TemplateItem, status: string, label: string) =>
    modal.confirm({
      title: tr("{{label}}券「{{name}}」？", { label, name: t.name }),
      onOk: async () => {
        try {
          await promotionApi.templateStatus(t.id!, status);
          message.success(tr("已{{label}}", { label }));
          refresh();
        } catch (e) {
          message.error(errorText(e, tr("操作失败")));
        }
      },
    });

  return (
    <>
      <Table<TemplateItem>
        rowKey="id"
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ x: "max-content", y: "calc(100vh - 360px)" }}
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={{ current: page, total: list.data?.total, pageSize: 20, showTotal: (n) => tr("共 {{n}} 条", { n }), onChange: setPage }}
        columns={[
          { title: tr("名称"), dataIndex: "name" },
          { title: tr("类型"), dataIndex: "type", render: (v: string) => COUPON_TYPE[v] ?? v },
          { title: tr("券面"), render: (_, t) => describeTemplate(t) },
          { title: tr("适用范围"), render: (_, t) => describeScope(t.scope) },
          {
            title: tr("发放"),
            render: (_, t) => (
              <Space size={4}>
                {t.purpose === "COMPENSATION" ? <Tag color="purple">{tr("赔付券")}</Tag> : DISTRIBUTION[t.distribution ?? ""]}
                {t.newBuyerOnly && <Tag>{tr("新人")}</Tag>}
                {t.crossSeller && <Tag color="blue">{tr("全站可用")}</Tag>}
              </Space>
            ),
          },
          { title: tr("已发 / 总量"), render: (_, t) => `${t.issuedCount ?? 0} / ${t.totalQuantity ?? tr("不限")}` },
          { title: tr("预算"), render: (_, t) => (t.budget ? `${money(t.usedAmount)} / ${money(t.budget)}` : tr("不限")) },
          {
            title: tr("状态"),
            dataIndex: "status",
            render: (v: string) => <Tag color={PROMOTION_STATUS[v]?.color}>{PROMOTION_STATUS[v]?.text ?? v}</Tag>,
          },
          {
            title: tr("操作"),
            render: (_, t) => (
              <Space size={4} wrap>
                {(t.status === "DRAFT" || t.status === "PAUSED") && (
                  <Button type="link" size="small" onClick={() => setEditing(t)}>
                    {tr("编辑")}</Button>
                )}
                {templateActions(t.status).map((a) => (
                  <Button key={a.status} type="link" size="small" onClick={() => change(t, a.status, a.label)}>
                    {a.label}
                  </Button>
                ))}
                {t.status === "ACTIVE" && t.purpose !== "COMPENSATION" && t.distribution !== "CODE" && (
                  <Button size="small" type="link" onClick={() => setIssuing(t)}>
                    {tr("发券")}</Button>
                )}
                {t.distribution === "CODE" && (
                  <Button size="small" type="link" onClick={() => setCodes(t)}>
                    {tr("优惠码")}</Button>
                )}
              </Space>
            ),
          },
        ]}
      />
      {(editing || creating) && (
        <TemplateModal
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
      {issuing && <IssueModal template={issuing} onClose={() => setIssuing(undefined)} />}
      {codes && <CodesModal template={codes} onClose={() => setCodes(undefined)} />}
    </>
  );
}

function TemplateModal({ initial, onClose, onSaved }: { initial?: TemplateItem; onClose: () => void; onSaved: () => void }) {
  const china = useChinaSite();
  const sym = currencySymbol(china);
  const { message } = App.useApp();
  const [form] = Form.useForm<FormValues>();
  const [saving, setSaving] = useState(false);
  const type = Form.useWatch("type", form) ?? initial?.type ?? "AMOUNT_OFF";
  const validityType = Form.useWatch("validityType", form) ?? initial?.validityType ?? "RELATIVE";
  const bearer = Form.useWatch("bearer", form) ?? initial?.bearer ?? "PLATFORM";
  const save = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    setSaving(true);
    try {
      await promotionApi.saveTemplate(toTemplateRequest(v, china, initial), initial?.id);
      message.success(tr("已保存"));
      onSaved();
    } catch (e) {
      message.error(errorText(e, tr("保存失败")));
    } finally {
      setSaving(false);
    }
  };
  return (
    <Modal open title={initial ? tr("编辑券模板") : tr("新建券模板")} onCancel={onClose} onOk={save} confirmLoading={saving} width={680}>
      <Form<FormValues>
        form={form}
        layout="vertical"
        initialValues={{
          name: initial?.name,
          type: initial?.type ?? "AMOUNT_OFF",
          faceValue: initial?.faceValue?.amount,
          percentOff: initial?.percentOff,
          maxDiscount: initial?.maxDiscount?.amount,
          threshold: initial?.threshold?.amount,
          validityType: initial?.validityType ?? "RELATIVE",
          validDays: initial?.validDays ?? 30,
          validFrom: toLocal(initial?.validFrom),
          validTo: toLocal(initial?.validTo),
          totalQuantity: initial?.totalQuantity,
          perUserLimit: initial?.perUserLimit ?? 1,
          distribution: initial?.distribution ?? "CLAIM",
          newBuyerOnly: initial?.newBuyerOnly,
          stackWithThreshold: initial?.stackWithThreshold ?? true,
          returnOnRefund: initial?.returnOnRefund ?? true,
          budget: initial?.budget?.amount,
          bearer: initial?.bearer ?? "PLATFORM",
          crossSeller: initial?.crossSeller,
          ...scopeFormValues(initial?.scope),
        }}
      >
        <Space wrap>
          <Form.Item name="name" label={tr("名称")} rules={[{ required: true, message: tr("请输入名称") }]}>
            <Input aria-label={tr("券名称")} maxLength={128} style={{ width: 240 }} />
          </Form.Item>
          <Form.Item name="type" label={tr("类型")}>
            <Select
              aria-label={tr("券类型")}
              style={{ width: 160 }}
              options={Object.entries(COUPON_TYPE).map(([value, label]) => ({ value, label }))}
            />
          </Form.Item>
          <Form.Item name="distribution" label={tr("发放方式")}>
            <Select
              aria-label={tr("发放方式")}
              style={{ width: 140 }}
              options={Object.entries(DISTRIBUTION).map(([value, label]) => ({ value, label }))}
            />
          </Form.Item>
        </Space>
        <Space wrap>
          {type === "PERCENT_OFF" ? (
            <>
              <Form.Item name="percentOff" label={tr("折扣（%）")} rules={[{ required: true, message: tr("请输入百分比") }]}>
                <Input aria-label={tr("百分比")} placeholder="10" />
              </Form.Item>
              <Form.Item name="maxDiscount" label={tr("封顶（{{sym}}）", { sym })}>
                <Input aria-label={tr("封顶")} />
              </Form.Item>
            </>
          ) : (
            <Form.Item
              name="faceValue"
              label={type === "SHIPPING_OFF" ? tr("运费抵扣上限（{{sym}}，空为全免）", { sym }) : tr("面额（{{sym}}）", { sym })}
              rules={[
                ({ getFieldValue }) => ({
                  validator: (_, v) =>
                    getFieldValue("type") === "AMOUNT_OFF" && !v ? Promise.reject(new Error(tr("请输入面额"))) : Promise.resolve(),
                }),
              ]}
            >
              <Input aria-label={tr("面额")} />
            </Form.Item>
          )}
          <Form.Item name="threshold" label={tr("门槛（{{sym}}，空为无门槛）", { sym })}>
            <Input aria-label={tr("门槛")} />
          </Form.Item>
        </Space>
        <ScopeFields initial={initial?.scope} />
        <Form.Item name="validityType" label={tr("有效期")}>
          <Radio.Group
            options={[
              { value: "RELATIVE", label: tr("领取后 N 天") },
              { value: "FIXED", label: tr("固定起止") },
            ]}
          />
        </Form.Item>
        {validityType === "RELATIVE" ? (
          <Form.Item name="validDays" label={tr("天数")} rules={[{ required: true, message: tr("请输入天数") }]}>
            <InputNumber aria-label={tr("天数")} min={1} max={3650} />
          </Form.Item>
        ) : (
          <Space>
            <Form.Item name="validFrom" label={tr("开始")} rules={[{ required: true, message: tr("开始") }]}>
              <Input aria-label={tr("有效期开始")} type="datetime-local" />
            </Form.Item>
            <Form.Item name="validTo" label={tr("结束")} rules={[{ required: true, message: tr("结束") }]}>
              <Input aria-label={tr("有效期结束")} type="datetime-local" />
            </Form.Item>
          </Space>
        )}
        <Space wrap>
          <Form.Item name="totalQuantity" label={tr("总量（空为不限）")}>
            <InputNumber aria-label={tr("总量")} min={1} />
          </Form.Item>
          <Form.Item name="perUserLimit" label={tr("每人限领")}>
            <InputNumber aria-label={tr("每人限领")} min={1} />
          </Form.Item>
          <Form.Item name="bearer" label={tr("出资方")}>
            <Select
              aria-label={tr("券出资方")}
              style={{ width: 200 }}
              options={[
                { value: "PLATFORM", label: tr("平台（带资，须设预算）") },
                { value: "SELLER", label: tr("卖家（不带资）") },
              ]}
            />
          </Form.Item>
          <Form.Item name="budget" label={tr("预算（{{sym}}）", { sym })}>
            <Input aria-label={tr("券预算")} />
          </Form.Item>
        </Space>
        <Space wrap>
          <Form.Item name="newBuyerOnly" valuePropName="checked">
            <Checkbox>{tr("仅限新客")}</Checkbox>
          </Form.Item>
          <Form.Item name="stackWithThreshold" valuePropName="checked">
            <Checkbox>{tr("可与满减同享")}</Checkbox>
          </Form.Item>
          <Form.Item name="returnOnRefund" valuePropName="checked">
            <Checkbox>{tr("整单退款时返还")}</Checkbox>
          </Form.Item>
          {bearer === "PLATFORM" && type !== "SHIPPING_OFF" && (
            <Form.Item name="crossSeller" valuePropName="checked">
              <Checkbox>{tr("所有商家的商品都能用（优惠由平台补给商家）")}</Checkbox>
            </Form.Item>
          )}
        </Space>
      </Form>
    </Modal>
  );
}

/**
 * 发券：名单（每行或逗号分隔一个买家 id，异步执行）、上传 CSV 名单（每行第一列为买家 id，首行可为表头，≤ 1 MB / 1 万人，变更 iteration-4 #385）
 * 或单张补发（关联客服工单号）。人群发券（Segment）二期随人群服务。
 */
export function IssueModal({ template, onClose }: { template: TemplateItem; onClose: () => void }) {
  const { message } = App.useApp();
  const [form] = Form.useForm<{ source: string; buyerIds?: string; caseNo?: string; notify?: boolean }>();
  const [saving, setSaving] = useState(false);
  const [file, setFile] = useState<File | null>(null);
  const source = Form.useWatch("source", form) ?? "INPUT";
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    if (v.source === "FILE" && !file) {
      message.error(tr("请选择 CSV 文件"));
      return;
    }
    const ids = (v.buyerIds ?? "").split(/[\s,]+/).map((s) => s.trim()).filter(Boolean);
    setSaving(true);
    try {
      const fileKey = v.source === "FILE" && file ? await promotionApi.uploadIssueList(file) : undefined;
      const r = await promotionApi.issue({
        batchNo: `ISS-${Date.now()}`,
        templateId: template.id,
        buyerIds: !fileKey && ids.length > 1 ? ids : undefined,
        buyerId: !fileKey && ids.length === 1 ? ids[0] : undefined,
        fileKey,
        caseNo: fileKey ? undefined : v.caseNo || undefined,
        notifyByEmail: !!v.notify,
      });
      message.success(r.status === "DONE" ? tr("已发放 {{issued}} 张，跳过 {{skipped}} 张", { issued: r.issued, skipped: r.skipped }) : tr("已提交批次 {{batchNo}}（{{planned}} 人）", { batchNo: r.batchNo, planned: r.planned }));
      onClose();
    } catch (e) {
      message.error(errorText(e, tr("发券失败")));
    } finally {
      setSaving(false);
    }
  };
  return (
    <Modal open title={tr("发券：{{name}}", { name: template.name })} onCancel={onClose} onOk={submit} confirmLoading={saving}>
      <Form form={form} layout="vertical" initialValues={{ source: "INPUT" }}>
        <Form.Item name="source" label={tr("名单来源")}>
          <Radio.Group
            options={[
              { value: "INPUT", label: tr("输入买家 ID") },
              { value: "FILE", label: tr("上传 CSV") },
            ]}
          />
        </Form.Item>
        {source === "FILE" ? (
          <Form.Item label={tr("CSV 文件（每行第一列为买家 ID，首行可为表头，最多 1 万人、1 MB）")}>
            <input
              aria-label={tr("名单文件")}
              type="file"
              accept=".csv,text/csv"
              onChange={(e) => setFile(e.target.files?.[0] ?? null)}
            />
          </Form.Item>
        ) : (
          <>
            <Form.Item
              name="buyerIds"
              label={tr("买家 ID（一个为单张补发，多个为批量）")}
              rules={[{ required: true, message: tr("请输入买家 ID") }]}
            >
              <Input.TextArea aria-label={tr("买家 ID")} rows={4} />
            </Form.Item>
            <Form.Item name="caseNo" label={tr("客服工单号（单张补发可填）")}>
              <Input aria-label={tr("工单号")} />
            </Form.Item>
          </>
        )}
        <Form.Item name="notify" valuePropName="checked">
          <Checkbox>{tr("邮件通知买家（遵循营销同意）")}</Checkbox>
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** 优惠码：创建通用码或生成一次性码批次（下载 CSV），列表可停用。 */
export function CodesModal({ template, onClose }: { template: TemplateItem; onClose: () => void }) {
  const currency = siteCurrency(useChinaSite());
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [form] = Form.useForm<{ kind: string; publicCode?: string; count?: number; maxRedemptions?: number; budget?: string }>();
  const [batch, setBatch] = useState<CodeBatch>();
  const kind = Form.useWatch("kind", form) ?? "PUBLIC";
  const list = useQuery({ queryKey: ["promo-codes", template.id], queryFn: () => promotionApi.codes(template.id!) });
  const generate = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      const r = await promotionApi.generateCodes({
        batchNo: `C${Date.now()}`,
        templateId: template.id,
        kind: v.kind,
        publicCode: v.kind === "PUBLIC" ? v.publicCode : undefined,
        count: v.kind === "ONE_TIME" ? v.count : undefined,
        maxRedemptions: v.kind === "PUBLIC" ? v.maxRedemptions : undefined,
        budget: v.kind === "PUBLIC" ? toMoney(v.budget, currency) : undefined,
      });
      setBatch(r);
      message.success(tr("已生成 {{count}} 个码", { count: r.count }));
      qc.invalidateQueries({ queryKey: ["promo-codes", template.id] });
    } catch (e) {
      message.error(errorText(e, tr("生成失败")));
    }
  };
  const disable = async (c: CodeItem) => {
    try {
      await promotionApi.disableCode(c.id!);
      message.success(tr("已停用"));
      qc.invalidateQueries({ queryKey: ["promo-codes", template.id] });
    } catch (e) {
      message.error(errorText(e, tr("停用失败")));
    }
  };
  return (
    <Modal open title={tr("优惠码：{{name}}", { name: template.name })} onCancel={onClose} footer={null} width={720}>
      <Form form={form} layout="inline" initialValues={{ kind: "PUBLIC", count: 100, maxRedemptions: 1000 }}>
        <Form.Item name="kind">
          <Radio.Group
            options={[
              { value: "PUBLIC", label: tr("通用码") },
              { value: "ONE_TIME", label: tr("一次性码") },
            ]}
          />
        </Form.Item>
        {kind === "PUBLIC" ? (
          <>
            <Form.Item name="publicCode" rules={[{ required: true, message: tr("码面") }]}>
              <Input aria-label={tr("码面")} placeholder="WELCOME10" />
            </Form.Item>
            <Form.Item name="maxRedemptions">
              <InputNumber aria-label={tr("兑换上限")} min={1} />
            </Form.Item>
            <Form.Item name="budget">
              <Input aria-label={tr("码预算")} placeholder={tr("预算 $")} />
            </Form.Item>
          </>
        ) : (
          <Form.Item name="count">
            <InputNumber aria-label={tr("数量")} min={1} max={10000} />
          </Form.Item>
        )}
        <Button type="primary" onClick={generate}>
          {tr("生成")}</Button>
      </Form>
      {batch && (
        <p style={{ marginTop: 12 }}>
          {tr("批次")}{" "}{batch.batchNo}：<a href={batch.downloadUrl}>{tr("下载 CSV")}</a>
        </p>
      )}
      <Table<CodeItem>
        style={{ marginTop: 12 }}
        rowKey="id"
        size="small"
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={false}
        columns={[
          { title: tr("码"), dataIndex: "code" },
          { title: tr("种类"), dataIndex: "kind", render: (v: string) => (v === "PUBLIC" ? tr("通用码") : tr("一次性码")) },
          { title: tr("已兑换 / 上限"), render: (_, c) => `${c.redeemedCount ?? 0} / ${c.maxRedemptions ?? tr("不限")}` },
          { title: tr("状态"), dataIndex: "status", render: (v: string) => CODE_STATUS[v] ?? v },
          {
            title: tr("操作"),
            render: (_, c) =>
              c.status !== "DISABLED" && (
                <Button size="small" danger onClick={() => disable(c)}>
                  {tr("停用")}</Button>
              ),
          },
        ]}
      />
    </Modal>
  );
}
