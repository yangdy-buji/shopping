import { currencySymbol, siteCurrency, useChinaSite } from "../../site";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Button, Checkbox, Form, Input, Modal, Select, Table, Tag } from "antd";
import { useState } from "react";
import { money, priceApi, time, type PriceGuardrailItem } from "./priceApi";
import { t } from "../../i18n";

const SCOPE_LABEL: Record<string, string> = { GLOBAL: t("全局"), CATEGORY: t("类目"), OFFER: t("商品") };

interface GuardrailForm {
  scope: "GLOBAL" | "CATEGORY" | "OFFER";
  scopeId?: string;
  minPrice?: string;
  maxPrice?: string;
  maxDropPct?: string;
  maxRisePct?: string;
  minMarginPct?: string;
  requireApproval?: boolean;
}

const pct = (v?: string) => (v ? Number(v) : undefined);
const toMoney = (v: string | undefined, currency: string) => (v ? { amount: v, currency } : undefined);

/**
 * 价格护栏：就近匹配（商品 &gt; 类目 &gt; 全局）；低于最低价或高于最高价直接拦截，其余命中需二次确认或审批。
 * 修改即时生效，记审计。类目护栏待商品子域提供 offer 类目后生效（见后端 CLAUDE.md）。
 */
export function GuardrailsPanel() {
  const { message, modal } = App.useApp();
  // 站点币种（中国站人民币）：护栏金额的币种与输入框前缀
  const china = useChinaSite();
  const currency = siteCurrency(china);
  const qc = useQueryClient();
  const [editing, setEditing] = useState<PriceGuardrailItem | "new">();
  const list = useQuery({ queryKey: ["price-guardrails"], queryFn: priceApi.guardrails });
  const current = editing === "new" ? undefined : editing;

  const save = (v: GuardrailForm) =>
    modal.confirm({
      title: t("保存后即时生效，确认保存？"),
      onOk: async () => {
        try {
          await priceApi.saveGuardrail({
            scope: v.scope,
            scopeId: v.scope === "GLOBAL" ? "0" : v.scopeId,
            minPrice: toMoney(v.minPrice, currency),
            maxPrice: toMoney(v.maxPrice, currency),
            maxDropPct: pct(v.maxDropPct),
            maxRisePct: pct(v.maxRisePct),
            minMarginPct: pct(v.minMarginPct),
            requireApproval: !!v.requireApproval,
          });
          message.success(t("已保存"));
          setEditing(undefined);
          qc.invalidateQueries({ queryKey: ["price-guardrails"] });
        } catch (e) {
          message.error(errorMessage(e, t("保存失败")));
        }
      },
    });

  return (
    <>
      <Button type="primary" style={{ marginBottom: 16 }} onClick={() => setEditing("new")}>
        {t("新增护栏")}</Button>
      <Table<PriceGuardrailItem>
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 420px)" }}
        rowKey="id"
        size="middle"
        loading={list.isPending}
        dataSource={list.data}
        pagination={false}
        columns={[
          { title: t("范围"), render: (_, r) => `${SCOPE_LABEL[r.scope ?? ""] ?? r.scope}${r.scope === "GLOBAL" ? "" : ` ${r.scopeId}`}` },
          { title: t("最低价"), dataIndex: "minPrice", render: money },
          { title: t("最高价"), dataIndex: "maxPrice", render: money },
          { title: t("单次最大降幅"), dataIndex: "maxDropPct", render: (v?: number) => (v == null ? "—" : `${v}%`) },
          { title: t("单次最大涨幅"), dataIndex: "maxRisePct", render: (v?: number) => (v == null ? "—" : `${v}%`) },
          { title: t("最低毛利率"), dataIndex: "minMarginPct", render: (v?: number) => (v == null ? "—" : `${v}%`) },
          { title: t("触发时"), dataIndex: "requireApproval", render: (v: boolean) => (v ? <Tag color="red">{t("主管审批")}</Tag> : <Tag>{t("二次确认")}</Tag>) },
          { title: t("更新时间"), dataIndex: "updatedAt", render: time },
          { title: t("操作"), render: (_, r) => <Button size="small" onClick={() => setEditing(r)}>{t("编辑")}</Button> },
        ]}
      />
      <Modal title={current ? t("编辑护栏") : t("新增护栏")} open={!!editing} onCancel={() => setEditing(undefined)} footer={null} destroyOnHidden>
        <Form<GuardrailForm>
          layout="vertical"
          initialValues={{
            scope: current?.scope ?? "OFFER",
            scopeId: current?.scope === "GLOBAL" ? undefined : current?.scopeId,
            minPrice: current?.minPrice?.amount,
            maxPrice: current?.maxPrice?.amount,
            maxDropPct: current?.maxDropPct?.toString(),
            maxRisePct: current?.maxRisePct?.toString(),
            minMarginPct: current?.minMarginPct?.toString(),
            requireApproval: current?.requireApproval ?? false,
          }}
          onFinish={save}
        >
          <Form.Item label={t("范围")} name="scope" rules={[{ required: true }]}>
            <Select aria-label={t("范围")} options={Object.entries(SCOPE_LABEL).map(([value, label]) => ({ value, label }))} />
          </Form.Item>
          <Form.Item noStyle shouldUpdate={(a, b) => a.scope !== b.scope}>
            {({ getFieldValue }) =>
              getFieldValue("scope") !== "GLOBAL" && (
                <Form.Item label={t("范围 ID（商品 ID 或类目 ID）")} name="scopeId" rules={[{ required: true }]}>
                  <Input />
                </Form.Item>
              )
            }
          </Form.Item>
          <Form.Item label={t("最低价")} name="minPrice">
            <Input prefix={currencySymbol(china)} />
          </Form.Item>
          <Form.Item label={t("最高价")} name="maxPrice">
            <Input prefix={currencySymbol(china)} />
          </Form.Item>
          <Form.Item label={t("单次最大降幅（%）")} name="maxDropPct">
            <Input />
          </Form.Item>
          <Form.Item label={t("单次最大涨幅（%）")} name="maxRisePct">
            <Input />
          </Form.Item>
          <Form.Item label={t("最低毛利率（%）")} name="minMarginPct">
            <Input />
          </Form.Item>
          <Form.Item name="requireApproval" valuePropName="checked">
            <Checkbox>{t("触发时需主管审批（否则仅二次确认）")}</Checkbox>
          </Form.Item>
          <Button type="primary" htmlType="submit">
            {t("保存")}</Button>
        </Form>
      </Modal>
    </>
  );
}
