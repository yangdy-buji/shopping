import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ApiError } from "@yuanyuan/api-client";
import { App, Button, Card, Checkbox, Descriptions, Form, Input, InputNumber, Space, Switch, Table, Tabs, Tag } from "antd";
import { useState } from "react";
import {
  RULE_LABELS,
  warehouseApi,
  type SourcingLogItem,
  type SourcingRuleChain,
  type SourcingRuleItem,
  type SourcingSimulation,
} from "./warehouseApi";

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
    <Card title="选仓规则">
      <Tabs
        items={[
          {
            key: "chain",
            label: "规则链",
            children: <ChainTab value={effective} loading={chain.isPending} onChange={setDraft} onPublished={() => setDraft(undefined)} />,
          },
          { key: "simulate", label: "模拟", children: <SimulateTab draft={effective} /> },
          { key: "logs", label: "选仓日志", children: <LogsTab /> },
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
      title: "发布选仓规则？",
      content: "发布后新订单立即按新规则选仓，建议先在“模拟”页签试算。",
      onOk: async () => {
        try {
          await warehouseApi.saveRuleChain(current());
          message.success("已发布");
          onPublished();
          qc.invalidateQueries({ queryKey: ["sourcing-chain"] });
        } catch (e) {
          message.error(e instanceof ApiError ? e.message : "发布失败");
        }
      },
    });

  return (
    <>
      <p>资格过滤（启用、配送区域、能力、可分配量）固定在前；以下比较规则按顺序依次筛选，平手时平台仓优先、再按仓库编号。</p>
      <Table<SourcingRuleItem>
        rowKey="ruleCode"
        loading={loading}
        dataSource={rules}
        pagination={false}
        columns={[
          { title: "顺序", render: (_, __, i) => i + 1 },
          { title: "规则", dataIndex: "ruleCode", render: (v: string) => RULE_LABELS[v] ?? v },
          {
            title: "启用",
            render: (_, r, i) => (
              <Switch aria-label={`启用 ${RULE_LABELS[r.ruleCode!]}`} checked={!!r.enabled} onChange={(v) => update(i, { enabled: v })} />
            ),
          },
          {
            title: "参数",
            render: (_, r, i) =>
              r.ruleCode === "NEAREST_ZONE" ? (
                <Space>
                  分区容差
                  <InputNumber
                    aria-label="分区容差"
                    min={0}
                    max={8}
                    value={Number((r.params as Record<string, unknown> | undefined)?.zoneTolerance ?? 0)}
                    onChange={(v) => update(i, { params: { zoneTolerance: v ?? 0 } })}
                  />
                </Space>
              ) : null,
          },
          {
            title: "调整",
            render: (_, r, i) => (
              <Space>
                <Button size="small" aria-label={`上移 ${RULE_LABELS[r.ruleCode!]}`} disabled={i === 0} onClick={() => move(i, -1)}>
                  上移
                </Button>
                <Button
                  size="small"
                  aria-label={`下移 ${RULE_LABELS[r.ruleCode!]}`}
                  disabled={i === rules.length - 1}
                  onClick={() => move(i, 1)}
                >
                  下移
                </Button>
              </Space>
            ),
          },
        ]}
      />
      <Space style={{ marginTop: 16 }} wrap>
        <span>同一卖家最多发货仓数</span>
        <InputNumber aria-label="最多发货仓数" min={1} max={3} value={maxPackages} onChange={(v) => setMaxPackages(v ?? 1)} />
        <Checkbox checked={fallback} onChange={(e) => setFallback(e.target.checked)}>
          无仓可发时允许动用安全库存（商家仓除外）
        </Checkbox>
        <Button type="primary" disabled={!value} onClick={publish}>发布</Button>
      </Space>
    </>
  );
}

type SimValues = { shipToZip?: string; lines?: string; historyDays?: number; useDraft?: boolean };

/** "9001 x2, 9002" → 模拟行。 */
export function parseLines(text: string) {
  return text
    .split(/[,\n]+/)
    .map((t) => t.trim())
    .filter(Boolean)
    .map((t) => {
      const [offerId, qty] = t.split(/\s*[x×*]\s*/i);
      return { offerId: offerId.trim(), quantity: (qty ?? "1").trim() };
    });
}

function SimulateTab({ draft }: { draft?: SourcingRuleChain }) {
  const { message } = App.useApp();
  const [result, setResult] = useState<SourcingSimulation>();
  const run = async (v: SimValues, history: boolean) => {
    try {
      setResult(
        await warehouseApi.simulate({
          shipToZip: history ? undefined : v.shipToZip,
          lines: history ? undefined : parseLines(v.lines ?? ""),
          historyDays: history ? v.historyDays ?? 7 : undefined,
          rules: v.useDraft ? draft?.rules : undefined,
        }),
      );
    } catch (e) {
      message.error(e instanceof ApiError ? e.message : "模拟失败");
    }
  };
  const [form] = Form.useForm<SimValues>();
  return (
    <>
      <Form<SimValues> form={form} layout="vertical" initialValues={{ historyDays: 7, useDraft: true }}>
        <Space wrap align="end">
          <Form.Item label="收货邮编" name="shipToZip">
            <Input style={{ width: 120 }} />
          </Form.Item>
          <Form.Item label="商品" name="lines" extra="offerId x 数量，逗号分隔">
            <Input style={{ width: 280 }} />
          </Form.Item>
          <Form.Item>
            <Button onClick={() => run(form.getFieldsValue(), false)}>单笔模拟</Button>
          </Form.Item>
          <Form.Item label="历史天数" name="historyDays">
            <InputNumber aria-label="历史天数" min={1} max={90} />
          </Form.Item>
          <Form.Item>
            <Button onClick={() => run(form.getFieldsValue(), true)}>历史批量模拟</Button>
          </Form.Item>
        </Space>
        <Form.Item name="useDraft" valuePropName="checked">
          <Checkbox>使用“规则链”页签中未发布的规则</Checkbox>
        </Form.Item>
      </Form>
      {result && (
        <>
          {result.sampleSize !== undefined && result.splitRate != null && (
            <Descriptions size="small" column={3}>
              <Descriptions.Item label="样本数">{result.sampleSize}</Descriptions.Item>
              <Descriptions.Item label="拆单率">{result.splitRate}</Descriptions.Item>
              <Descriptions.Item label="平均分区">{result.avgZone}</Descriptions.Item>
            </Descriptions>
          )}
          {(result.allocations ?? []).length > 0 && (
            <Table
              rowKey={(r) => `${r.offerId}-${r.warehouseId}`}
              size="small"
              pagination={false}
              dataSource={result.allocations}
              columns={[
                { title: "offerId", dataIndex: "offerId" },
                { title: "发货仓", dataIndex: "warehouseId", render: (v?: string) => v ?? "—" },
                { title: "可配送", dataIndex: "deliverable", render: (v: boolean) => (v ? <Tag color="green">是</Tag> : <Tag color="red">缺货</Tag>) },
              ]}
            />
          )}
          <ul>
            {(result.trace ?? []).map((t, i) => (
              <li key={i}>
                {RULE_LABELS[t.ruleCode ?? ""] ?? t.ruleCode}：保留仓 {(t.keptWarehouseIds ?? []).join(", ")}（{t.reason}）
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
        aria-label="按单号搜索"
        placeholder="父单号或改派请求号"
        allowClear
        style={{ width: 280, marginBottom: 16 }}
        onSearch={(v) => {
          setPage(1);
          setBizNo(v || undefined);
        }}
      />
      <Table<SourcingLogItem>
        rowKey={(r) => `${r.bizNo}-${r.createdAt}`}
        loading={logs.isPending}
        dataSource={logs.data?.items}
        pagination={{ current: page, pageSize: 20, total: logs.data?.total, onChange: setPage }}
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
                  排除 {String(x.code)}：{String(x.reason)}
                </li>
              ))}
            </ul>
          ),
        }}
        columns={[
          { title: "单号", dataIndex: "bizNo" },
          { title: "收货邮编", dataIndex: "shipToZip" },
          { title: "拆仓", dataIndex: "split", render: (v: boolean) => (v ? <Tag color="orange">拆仓</Tag> : "否") },
          { title: "动用安全库存", dataIndex: "fallbackUsed", render: (v: boolean) => (v ? "是" : "否") },
          { title: "时间", dataIndex: "createdAt" },
        ]}
      />
    </>
  );
}
