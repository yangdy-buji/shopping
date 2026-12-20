import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Card, Checkbox, Col, Descriptions, Form, Input, InputNumber, Row, Space, Switch, Table, Tabs, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useState } from "react";
import {
  RULE_LABELS,
  warehouseApi,
  type SourcingLogItem,
  type SourcingRuleChain,
  type SourcingRuleItem,
  type SourcingSimulation,
} from "./warehouseApi";
import { t as tr } from "../../i18n";
import { formatSiteTime } from "../../siteTime";

/** 规则按 sortOrder 排序、顺序号连续。 */
function normalize(c: SourcingRuleChain): SourcingRuleChain {
  const rules = [...(c.rules ?? [])].sort((a, b) => (a.sortOrder ?? 0) - (b.sortOrder ?? 0));
  return { ...c, rules: rules.map((r, i) => ({ ...r, sortOrder: i + 1 })) };
}

/** 选仓规则（管理后台 #7）：规则链顺序与参数（发布前二次确认）、单笔与历史批量模拟、选仓日志。 */
export function SourcingRulesPage() {
  const chain = useQuery({ queryKey: ["sourcing-chain"], queryFn: warehouseApi.ruleChain });
  const [draft, setDraft] = useState<SourcingRuleChain>();
  const effective = draft ?? (chain.data ? normalize(chain.data) : undefined);
  return (
    <Card title={tr("选仓规则")}>
      <Tabs
        items={[
          {
            key: "chain",
            label: tr("规则链"),
            children: <ChainTab value={effective} loading={chain.isPending} onChange={setDraft} onPublished={() => setDraft(undefined)} />,
          },
          { key: "simulate", label: tr("模拟"), children: <SimulateTab draft={effective} /> },
          { key: "logs", label: tr("选仓日志"), children: <LogsTab /> },
        ]}
      />
    </Card>
  );
}

function ChainTab({
  value,
  loading,
  onChange,
  onPublished,
}: {
  value?: SourcingRuleChain;
  loading: boolean;
  onChange: (c: SourcingRuleChain) => void;
  onPublished: () => void;
}) {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const rules = value?.rules ?? [];
  const maxPackages = value?.maxPackages ?? 3;
  const fallback = !!value?.allowSafetyStockFallback;
  const set = (patch: Partial<SourcingRuleChain>) => value && onChange(normalize({ ...value, ...patch }));
  const setRules = (next: SourcingRuleItem[]) => set({ rules: next.map((r, i) => ({ ...r, sortOrder: i + 1 })) });
  const setMaxPackages = (v: number) => set({ maxPackages: v });
  const setFallback = (v: boolean) => set({ allowSafetyStockFallback: v });
  const current = (): SourcingRuleChain => normalize(value!);

  const move = (i: number, d: number) => {
    const next = [...rules];
    [next[i], next[i + d]] = [next[i + d], next[i]];
    setRules(next);
  };
  const update = (i: number, patch: Partial<SourcingRuleItem>) =>
    setRules(rules.map((r, j) => (j === i ? { ...r, ...patch } : r)));

  const publish = () =>
    modal.confirm({
      title: tr("发布选仓规则？"),
      content: tr("发布后新订单立即按新规则选仓，建议先在“模拟”页签试算。"),
      onOk: async () => {
        try {
          await warehouseApi.saveRuleChain(current());
          message.success(tr("已发布"));
          onPublished();
          qc.invalidateQueries({ queryKey: ["sourcing-chain"] });
        } catch (e) {
          message.error(errorMessage(e, tr("发布失败")));
        }
      },
    });

  return (
    <>
      <Typography.Paragraph type="secondary">{tr("资格过滤（启用、配送区域、能力、可分配量）固定在前；以下比较规则按顺序依次筛选，平手时平台仓优先、再按仓库编号。")}</Typography.Paragraph>
      <Table<SourcingRuleItem>
        rowKey="ruleCode"
        size="middle"
        loading={loading}
        dataSource={rules}
        pagination={false}
        columns={[
          { title: tr("顺序"), width: 70, render: (_, __, i) => i + 1 },
          { title: tr("规则"), dataIndex: "ruleCode", render: (v: string) => RULE_LABELS[v] ?? v },
          {
            title: tr("启用"),
            width: 80,
            render: (_, r, i) => (
              <Switch aria-label={tr("启用 {{value}}", { value: RULE_LABELS[r.ruleCode!] })} checked={!!r.enabled} onChange={(v) => update(i, { enabled: v })} />
            ),
          },
          {
            title: tr("参数"),
            render: (_, r, i) =>
              r.ruleCode === "NEAREST_ZONE" ? (
                <Space>
                  {tr("分区容差")}<InputNumber
                    aria-label={tr("分区容差")}
                    min={0}
                    max={8}
                    value={Number((r.params as Record<string, unknown> | undefined)?.zoneTolerance ?? 0)}
                    onChange={(v) => update(i, { params: { zoneTolerance: v ?? 0 } })}
                  />
                </Space>
              ) : r.ruleCode === "NEAREST_PROVINCE" ? (
                <Space>
                  {tr("时效容差（天）")}<InputNumber
                    aria-label={tr("时效容差（天）")}
                    min={0}
                    max={10}
                    value={Number((r.params as Record<string, unknown> | undefined)?.dayTolerance ?? 0)}
                    onChange={(v) => update(i, { params: { dayTolerance: v ?? 0 } })}
                  />
                </Space>
              ) : null,
          },
          {
            title: tr("调整"),
            width: 140,
            render: (_, r, i) => (
              <Space size={0}>
                <Button size="small" type="link" aria-label={tr("上移 {{value}}", { value: RULE_LABELS[r.ruleCode!] })} disabled={i === 0} onClick={() => move(i, -1)}>
                  {tr("上移")}</Button>
                <Button
                  size="small"
                  type="link"
                  aria-label={tr("下移 {{value}}", { value: RULE_LABELS[r.ruleCode!] })}
                  disabled={i === rules.length - 1}
                  onClick={() => move(i, 1)}
                >
                  {tr("下移")}</Button>
              </Space>
            ),
          },
        ]}
      />
      <Card size="small" style={{ marginTop: 16 }}>
        <Space style={{ width: "100%", justifyContent: "space-between" }} wrap>
          <Space wrap>
            <span>{tr("同一卖家最多发货仓数")}</span>
            <InputNumber aria-label={tr("最多发货仓数")} min={1} max={3} value={maxPackages} onChange={(v) => setMaxPackages(v ?? 1)} />
            <Checkbox checked={fallback} onChange={(e) => setFallback(e.target.checked)}>
              {tr("无仓可发时允许动用安全库存（商家仓除外）")}</Checkbox>
          </Space>
          <Button type="primary" disabled={!value} onClick={publish}>{tr("发布")}</Button>
        </Space>
      </Card>
    </>
  );
}

type SimLine = { offerId?: string; quantity?: number | null };
type SimValues = { shipToZip?: string; lines?: SimLine[]; historyDays?: number; useDraft?: boolean };

/** 表单行 → 模拟行：空行忽略，数量缺省 1（变更 iteration-5 #797，原来手写“9001 x2, 9002”）。 */
export function toSimLines(rows: SimLine[] = []) {
  return rows
    .filter((r) => (r?.offerId ?? "").trim())
    .map((r) => ({ offerId: r.offerId!.trim(), quantity: String(r.quantity ?? 1) }));
}

function SimulateTab({ draft }: { draft?: SourcingRuleChain }) {
  const { message } = App.useApp();
  const [result, setResult] = useState<SourcingSimulation>();
  const run = async (v: SimValues, history: boolean) => {
    try {
      setResult(
        await warehouseApi.simulate({
          shipToZip: history ? undefined : v.shipToZip,
          lines: history ? undefined : toSimLines(v.lines),
          historyDays: history ? v.historyDays ?? 7 : undefined,
          rules: v.useDraft ? draft?.rules : undefined,
        }),
      );
    } catch (e) {
      message.error(errorMessage(e, tr("模拟失败")));
    }
  };
  const [form] = Form.useForm<SimValues>();
  return (
    <>
      <Form<SimValues> form={form} layout="vertical" initialValues={{ historyDays: 7, useDraft: true, lines: [{ quantity: 1 }] }}>
        <Row gutter={16}>
          <Col xs={24} xl={14}>
            <Card size="small" title={tr("单笔模拟")} style={{ height: "100%" }}>
              <Form.Item label={tr("收货邮编")} name="shipToZip" rules={[{ pattern: /^\d{5}$/, message: tr("请输入 5 位邮编") }]}>
                <Input style={{ width: 200 }} />
              </Form.Item>
              <Form.List name="lines">
                {(fields, { add, remove }) => (
                  <Form.Item label={tr("商品")}>
                    {fields.map((f, i) => (
                      <Space key={f.key} align="baseline" style={{ display: "flex", marginBottom: 8 }}>
                        <Form.Item name={[f.name, "offerId"]} noStyle>
                          <Input aria-label={tr("商品 ID {{n}}", { n: i + 1 })} placeholder={tr("商品 ID")} style={{ width: 200 }} />
                        </Form.Item>
                        <Form.Item name={[f.name, "quantity"]} noStyle>
                          <InputNumber aria-label={tr("数量 {{n}}", { n: i + 1 })} min={1} precision={0} addonAfter={tr("件")} style={{ width: 130 }} />
                        </Form.Item>
                        {fields.length > 1 && (
                          <Button type="link" danger onClick={() => remove(f.name)}>
                            {tr("删除")}
                          </Button>
                        )}
                      </Space>
                    ))}
                    <Button onClick={() => add({ quantity: 1 })}>{tr("+ 添加商品")}</Button>
                  </Form.Item>
                )}
              </Form.List>
              <Button type="primary" onClick={() => run(form.getFieldsValue(), false)}>{tr("单笔模拟")}</Button>
            </Card>
          </Col>
          <Col xs={24} xl={10}>
            <Card size="small" title={tr("历史批量模拟")} style={{ height: "100%" }}>
              <Form.Item label={tr("历史天数")} name="historyDays">
                <InputNumber aria-label={tr("历史天数")} min={1} max={90} addonAfter={tr("天")} style={{ width: 140 }} />
              </Form.Item>
              <Button onClick={() => run(form.getFieldsValue(), true)}>{tr("历史批量模拟")}</Button>
            </Card>
          </Col>
        </Row>
        <Form.Item name="useDraft" valuePropName="checked" style={{ marginTop: 16 }}>
          <Checkbox>{tr("使用“规则链”页签中未发布的规则")}</Checkbox>
        </Form.Item>
      </Form>
      {result && (
        <>
          {result.sampleSize !== undefined && result.splitRate != null && (
            <Descriptions size="small" column={3}>
              <Descriptions.Item label={tr("样本数")}>{result.sampleSize}</Descriptions.Item>
              <Descriptions.Item label={tr("拆单率")}>{result.splitRate}</Descriptions.Item>
              <Descriptions.Item label={tr("平均分区")}>{result.avgZone}</Descriptions.Item>
            </Descriptions>
          )}
          {(result.allocations ?? []).length > 0 && (
            <Table
              rowKey={(r) => `${r.offerId}-${r.warehouseId}`}
              size="small"
              pagination={false}
              dataSource={result.allocations}
              columns={[
                { title: tr("商品 ID"), dataIndex: "offerId" },
                { title: tr("发货仓"), dataIndex: "warehouseId", render: (v?: string) => v ?? "—" },
                { title: tr("可配送"), dataIndex: "deliverable", render: (v: boolean) => (v ? <Tag color="green">{tr("是")}</Tag> : <Tag color="red">{tr("缺货")}</Tag>) },
              ]}
            />
          )}
          <ul>
            {(result.trace ?? []).map((t, i) => (
              <li key={i}>
                {RULE_LABELS[t.ruleCode ?? ""] ?? t.ruleCode}{tr("：保留仓")}{" "}{(t.keptWarehouseIds ?? []).join(", ")}（{t.reason}）
              </li>
            ))}
          </ul>
        </>
      )}
    </>
  );
}

function LogsTab() {
  const [page, setPage] = useState(1);
  const [bizNo, setBizNo] = useState<string>();
  const logs = useQuery({ queryKey: ["sourcing-logs", page, bizNo], queryFn: () => warehouseApi.logs({ page, size: 20, bizNo }) });
  return (
    <>
      <Input.Search
        aria-label={tr("按单号搜索")}
        placeholder={tr("父单号或改派请求号")}
        allowClear
        style={{ width: 280, marginBottom: 16 }}
        onSearch={(v) => {
          setPage(1);
          setBizNo(v || undefined);
        }}
      />
      <Table<SourcingLogItem>
        rowKey={(r) => `${r.bizNo}-${r.createdAt}`}
        size="middle"
        sticky={{ offsetHeader: 56 }}
        scroll={{ y: "calc(100vh - 420px)" }}
        loading={logs.isPending}
        dataSource={logs.data?.items}
        pagination={{ current: page, pageSize: 20, total: logs.data?.total, onChange: setPage, showTotal: (n) => tr("共 {{n}} 条", { n }) }}
        expandable={{
          expandedRowRender: (r) => (
            <ul>
              {(r.ruleTrace ?? []).map((t, i) => (
                <li key={i}>
                  {RULE_LABELS[t.ruleCode ?? ""] ?? t.ruleCode}：{(t.keptWarehouseIds ?? []).join(", ")}（{t.reason}）
                </li>
              ))}
              {(r.excluded ?? []).map((x, i) => (
                <li key={`x${i}`}>
                  {tr("排除")}{" "}{String(x.code)}：{String(x.reason)}
                </li>
              ))}
            </ul>
          ),
        }}
        columns={[
          { title: tr("单号"), dataIndex: "bizNo" },
          { title: tr("收货邮编"), dataIndex: "shipToZip" },
          { title: tr("拆仓"), dataIndex: "split", width: 90, render: (v: boolean) => (v ? <Tag color="orange">{tr("拆仓")}</Tag> : tr("否")) },
          { title: tr("动用安全库存"), dataIndex: "fallbackUsed", width: 120, render: (v: boolean) => (v ? <Tag color="orange">{tr("是")}</Tag> : tr("否")) },
          { title: tr("时间"), dataIndex: "createdAt", width: 180, render: (v?: string) => (v ? formatSiteTime(v) : "—") },
        ]}
      />
    </>
  );
}
