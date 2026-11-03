import { useQuery, useQueryClient } from "@tanstack/react-query";
import { App, Button, Checkbox, Form, Input, InputNumber, Modal, Radio, Select, Space, Table, Tag } from "antd";
import { useState } from "react";
import {
  COUPON_TYPE,
  DISTRIBUTION,
  PROMOTION_STATUS,
  describeTemplate,
  errorText,
  money,
  promotionApi,
  toIso,
  toLocal,
  usd,
  type CodeBatch,
  type CodeItem,
  type TemplateItem,
  type TemplateRequest,
} from "./promotionApi";

type FormValues = {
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
};

export function toTemplateRequest(v: FormValues): TemplateRequest {
  return {
    name: v.name,
    type: v.type,
    faceValue: v.type === "PERCENT_OFF" ? undefined : usd(v.faceValue),
    percentOff: v.type === "PERCENT_OFF" ? v.percentOff : undefined,
    maxDiscount: v.type === "PERCENT_OFF" ? usd(v.maxDiscount) : undefined,
    threshold: usd(v.threshold),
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
    budget: usd(v.budget),
    bearer: v.bearer,
  };
}

/** 模板状态迁移：草稿 / 已暂停可上线，上线可暂停，未结束可结束。 */
export function templateActions(status?: string): { status: string; label: string }[] {
  const out: { status: string; label: string }[] = [];
  if (status === "DRAFT" || status === "PAUSED") out.push({ status: "ACTIVE", label: "上线" });
  if (status === "ACTIVE") out.push({ status: "PAUSED", label: "暂停" });
  if (status !== "ENDED") out.push({ status: "ENDED", label: "结束" });
  return out;
}

/** 券模板（含运费券）、发券（名单批量或客服单张补发）与优惠码（通用码 / 一次性码批量生成、下载、停用）。 */
export function TemplatesTab() {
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
      title: `${label}券「${t.name}」？`,
      onOk: async () => {
        try {
          await promotionApi.templateStatus(t.id!, status);
          message.success(`已${label}`);
          refresh();
        } catch (e) {
          message.error(errorText(e, "操作失败"));
        }
      },
    });

  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <Button type="primary" onClick={() => setEditing("new")}>
          新建券模板
        </Button>
      </Space>
      <Table<TemplateItem>
        rowKey="id"
        loading={list.isPending}
        dataSource={list.data?.items}
        pagination={{ current: page, total: list.data?.total, pageSize: 20, onChange: setPage }}
        columns={[
          { title: "名称", dataIndex: "name" },
          { title: "类型", dataIndex: "type", render: (v: string) => COUPON_TYPE[v] ?? v },
          { title: "券面", render: (_, t) => describeTemplate(t) },
          {
            title: "发放",
            render: (_, t) => (
              <Space size={4}>
                {t.purpose === "COMPENSATION" ? <Tag color="purple">赔付券</Tag> : DISTRIBUTION[t.distribution ?? ""]}
                {t.newBuyerOnly && <Tag>新人</Tag>}
              </Space>
            ),
          },
          { title: "已发 / 总量", render: (_, t) => `${t.issuedCount ?? 0} / ${t.totalQuantity ?? "不限"}` },
          { title: "预算", render: (_, t) => (t.budget ? `${money(t.usedAmount)} / ${money(t.budget)}` : "不限") },
          {
            title: "状态",
            dataIndex: "status",
            render: (v: string) => <Tag color={PROMOTION_STATUS[v]?.color}>{PROMOTION_STATUS[v]?.text ?? v}</Tag>,
          },
          {
            title: "操作",
            render: (_, t) => (
              <Space size={4} wrap>
                {(t.status === "DRAFT" || t.status === "PAUSED") && (
                  <Button size="small" onClick={() => setEditing(t)}>
                    编辑
                  </Button>
                )}
                {templateActions(t.status).map((a) => (
                  <Button key={a.status} size="small" onClick={() => change(t, a.status, a.label)}>
                    {a.label}
                  </Button>
                ))}
                {t.status === "ACTIVE" && t.purpose !== "COMPENSATION" && t.distribution !== "CODE" && (
                  <Button size="small" type="link" onClick={() => setIssuing(t)}>
                    发券
                  </Button>
                )}
                {t.distribution === "CODE" && (
                  <Button size="small" type="link" onClick={() => setCodes(t)}>
                    优惠码
                  </Button>
                )}
              </Space>
            ),
          },
        ]}
      />
      {editing && (
        <TemplateModal
          initial={editing === "new" ? undefined : editing}
          onClose={() => setEditing(undefined)}
          onSaved={() => {
            setEditing(undefined);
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
  const { message } = App.useApp();
  const [form] = Form.useForm<FormValues>();
  const [saving, setSaving] = useState(false);
  const type = Form.useWatch("type", form) ?? initial?.type ?? "AMOUNT_OFF";
  const validityType = Form.useWatch("validityType", form) ?? initial?.validityType ?? "RELATIVE";
  const save = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    setSaving(true);
    try {
      await promotionApi.saveTemplate(toTemplateRequest(v), initial?.id);
      message.success("已保存");
      onSaved();
    } catch (e) {
      message.error(errorText(e, "保存失败"));
    } finally {
      setSaving(false);
    }
  };
  return (
    <Modal open title={initial ? "编辑券模板" : "新建券模板"} onCancel={onClose} onOk={save} confirmLoading={saving} width={680}>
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
        }}
      >
        <Space wrap>
          <Form.Item name="name" label="名称" rules={[{ required: true, message: "请输入名称" }]}>
            <Input aria-label="券名称" maxLength={128} style={{ width: 240 }} />
          </Form.Item>
          <Form.Item name="type" label="类型">
            <Select
              aria-label="券类型"
              style={{ width: 160 }}
              options={Object.entries(COUPON_TYPE).map(([value, label]) => ({ value, label }))}
            />
          </Form.Item>
          <Form.Item name="distribution" label="发放方式">
            <Select
              aria-label="发放方式"
              style={{ width: 140 }}
              options={Object.entries(DISTRIBUTION).map(([value, label]) => ({ value, label }))}
            />
          </Form.Item>
        </Space>
        <Space wrap>
          {type === "PERCENT_OFF" ? (
            <>
              <Form.Item name="percentOff" label="折扣（%）" rules={[{ required: true, message: "请输入百分比" }]}>
                <Input aria-label="百分比" placeholder="10" />
              </Form.Item>
              <Form.Item name="maxDiscount" label="封顶（$）">
                <Input aria-label="封顶" />
              </Form.Item>
            </>
          ) : (
            <Form.Item
              name="faceValue"
              label={type === "SHIPPING_OFF" ? "运费抵扣上限（$，空为全免）" : "面额（$）"}
              rules={[
                ({ getFieldValue }) => ({
                  validator: (_, v) =>
                    getFieldValue("type") === "AMOUNT_OFF" && !v ? Promise.reject(new Error("请输入面额")) : Promise.resolve(),
                }),
              ]}
            >
              <Input aria-label="面额" />
            </Form.Item>
          )}
          <Form.Item name="threshold" label="门槛（$，空为无门槛）">
            <Input aria-label="门槛" />
          </Form.Item>
        </Space>
        <Form.Item name="validityType" label="有效期">
          <Radio.Group
            options={[
              { value: "RELATIVE", label: "领取后 N 天" },
              { value: "FIXED", label: "固定起止" },
            ]}
          />
        </Form.Item>
        {validityType === "RELATIVE" ? (
          <Form.Item name="validDays" label="天数" rules={[{ required: true, message: "请输入天数" }]}>
            <InputNumber aria-label="天数" min={1} max={3650} />
          </Form.Item>
        ) : (
          <Space>
            <Form.Item name="validFrom" label="开始" rules={[{ required: true, message: "开始" }]}>
              <Input aria-label="有效期开始" type="datetime-local" />
            </Form.Item>
            <Form.Item name="validTo" label="结束" rules={[{ required: true, message: "结束" }]}>
              <Input aria-label="有效期结束" type="datetime-local" />
            </Form.Item>
          </Space>
        )}
        <Space wrap>
          <Form.Item name="totalQuantity" label="总量（空为不限）">
            <InputNumber aria-label="总量" min={1} />
          </Form.Item>
          <Form.Item name="perUserLimit" label="每人限领">
            <InputNumber aria-label="每人限领" min={1} />
          </Form.Item>
          <Form.Item name="bearer" label="出资方">
            <Select
              aria-label="券出资方"
              style={{ width: 200 }}
              options={[
                { value: "PLATFORM", label: "平台（带资，须设预算）" },
                { value: "SELLER", label: "卖家（不带资）" },
              ]}
            />
          </Form.Item>
          <Form.Item name="budget" label="预算（$）">
            <Input aria-label="券预算" />
          </Form.Item>
        </Space>
        <Space wrap>
          <Form.Item name="newBuyerOnly" valuePropName="checked">
            <Checkbox>仅限新客</Checkbox>
          </Form.Item>
          <Form.Item name="stackWithThreshold" valuePropName="checked">
            <Checkbox>可与满减同享</Checkbox>
          </Form.Item>
          <Form.Item name="returnOnRefund" valuePropName="checked">
            <Checkbox>整单退款时返还</Checkbox>
          </Form.Item>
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
      message.error("请选择 CSV 文件");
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
      message.success(r.status === "DONE" ? `已发放 ${r.issued} 张，跳过 ${r.skipped} 张` : `已提交批次 ${r.batchNo}（${r.planned} 人）`);
      onClose();
    } catch (e) {
      message.error(errorText(e, "发券失败"));
    } finally {
      setSaving(false);
    }
  };
  return (
    <Modal open title={`发券：${template.name}`} onCancel={onClose} onOk={submit} confirmLoading={saving}>
      <Form form={form} layout="vertical" initialValues={{ source: "INPUT" }}>
        <Form.Item name="source" label="名单来源">
          <Radio.Group
            options={[
              { value: "INPUT", label: "输入买家 ID" },
              { value: "FILE", label: "上传 CSV" },
            ]}
          />
        </Form.Item>
        {source === "FILE" ? (
          <Form.Item label="CSV 文件（每行第一列为买家 ID，首行可为表头，最多 1 万人、1 MB）">
            <input
              aria-label="名单文件"
              type="file"
              accept=".csv,text/csv"
              onChange={(e) => setFile(e.target.files?.[0] ?? null)}
            />
          </Form.Item>
        ) : (
          <>
            <Form.Item
              name="buyerIds"
              label="买家 ID（一个为单张补发，多个为批量）"
              rules={[{ required: true, message: "请输入买家 ID" }]}
            >
              <Input.TextArea aria-label="买家 ID" rows={4} />
            </Form.Item>
            <Form.Item name="caseNo" label="客服工单号（单张补发可填）">
              <Input aria-label="工单号" />
            </Form.Item>
          </>
        )}
        <Form.Item name="notify" valuePropName="checked">
          <Checkbox>邮件通知买家（遵循营销同意）</Checkbox>
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** 优惠码：创建通用码或生成一次性码批次（下载 CSV），列表可停用。 */
export function CodesModal({ template, onClose }: { template: TemplateItem; onClose: () => void }) {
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
        budget: v.kind === "PUBLIC" ? usd(v.budget) : undefined,
      });
      setBatch(r);
      message.success(`已生成 ${r.count} 个码`);
      qc.invalidateQueries({ queryKey: ["promo-codes", template.id] });
    } catch (e) {
      message.error(errorText(e, "生成失败"));
    }
  };
  const disable = async (c: CodeItem) => {
    try {
      await promotionApi.disableCode(c.id!);
      message.success("已停用");
      qc.invalidateQueries({ queryKey: ["promo-codes", template.id] });
    } catch (e) {
      message.error(errorText(e, "停用失败"));
    }
  };
  return (
    <Modal open title={`优惠码：${template.name}`} onCancel={onClose} footer={null} width={720}>
      <Form form={form} layout="inline" initialValues={{ kind: "PUBLIC", count: 100, maxRedemptions: 1000 }}>
        <Form.Item name="kind">
          <Radio.Group
            options={[
              { value: "PUBLIC", label: "通用码" },
              { value: "ONE_TIME", label: "一次性码" },
            ]}
          />
        </Form.Item>
        {kind === "PUBLIC" ? (
          <>
            <Form.Item name="publicCode" rules={[{ required: true, message: "码面" }]}>
              <Input aria-label="码面" placeholder="WELCOME10" />
            </Form.Item>
            <Form.Item name="maxRedemptions">
              <InputNumber aria-label="兑换上限" min={1} />
            </Form.Item>
            <Form.Item name="budget">
              <Input aria-label="码预算" placeholder="预算 $" />
            </Form.Item>
          </>
        ) : (
          <Form.Item name="count">
            <InputNumber aria-label="数量" min={1} max={10000} />
          </Form.Item>
        )}
        <Button type="primary" onClick={generate}>
          生成
        </Button>
      </Form>
      {batch && (
        <p style={{ marginTop: 12 }}>
          批次 {batch.batchNo}：<a href={batch.downloadUrl}>下载 CSV</a>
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
          { title: "码", dataIndex: "code" },
          { title: "种类", dataIndex: "kind", render: (v: string) => (v === "PUBLIC" ? "通用码" : "一次性码") },
          { title: "已兑换 / 上限", render: (_, c) => `${c.redeemedCount ?? 0} / ${c.maxRedemptions ?? "不限"}` },
          { title: "状态", dataIndex: "status" },
          {
            title: "操作",
            render: (_, c) =>
              c.status !== "DISABLED" && (
                <Button size="small" danger onClick={() => disable(c)}>
                  停用
                </Button>
              ),
          },
        ]}
      />
    </Modal>
  );
}
