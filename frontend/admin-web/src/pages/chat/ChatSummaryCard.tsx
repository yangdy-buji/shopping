import { useQuery } from "@tanstack/react-query";
import { Alert, Button, Descriptions, Select, Space, Spin, Typography } from "antd";
import { useState } from "react";
import { t } from "../../i18n";
import { LoadError } from "../b2b/LoadError";
import { isFinal, pollEvery, time, type ChatSummary } from "./chatApi";

/** 总结在转人工、关闭、闲置后由任务生成，没有推送：打开着就隔一会儿看看有没有新版。 */
const REFRESH_MS = 30_000;

const FIELDS: { key: Exclude<keyof ChatSummary, symbol | number>; label: string }[] = [
  { key: "companyRole", label: t("公司与角色") },
  { key: "items", label: t("想要的商品") },
  { key: "quantity", label: t("数量") },
  { key: "market", label: t("市场") },
  { key: "useCase", label: t("用途") },
  { key: "customization", label: t("定制") },
  { key: "timing", label: t("时间") },
  { key: "budget", label: t("预算信号") },
  { key: "concerns", label: t("顾虑") },
  { key: "unresolved", label: t("未解决问题") },
  { key: "aiAnswered", label: t("AI 已答要点") },
  { key: "nextStep", label: t("建议下一步") },
];

function value(s: ChatSummary, key: keyof ChatSummary) {
  const v = s[key];
  if (Array.isArray(v)) {
    return v.length ? (
      <ul style={{ margin: 0, paddingInlineStart: 18 }}>
        {v.map((x, i) => (
          <li key={i} style={{ overflowWrap: "anywhere" }}>
            {x}
          </li>
        ))}
      </ul>
    ) : null;
  }
  return v ? <span style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>{v}</span> : null;
}

/** 会话总结：最新版与历史版本，点消息号跳到原文。文字一律按纯文本显示；不进查询缓存（买家写的内容关掉即丢）。 */
export function ChatSummaryCard({
  queryKey,
  load,
  onJump,
  live,
}: {
  queryKey: readonly unknown[];
  load: () => Promise<{ items?: ChatSummary[] }>;
  onJump?: (seq: number) => void;
  /** 会话还会有新总结：隔一会儿取一次。 */
  live?: boolean;
}) {
  const q = useQuery({ meta: { silentError: true },
    queryKey,
    queryFn: load,
    gcTime: 0,
    refetchInterval: live ? () => pollEvery(REFRESH_MS) : false,
    retry: (count, e) => !isFinal(e) && count < 1,
  });
  const [picked, setPicked] = useState<number>();
  const items = q.data?.items ?? [];
  if (q.isPending) return <Spin size="small" />;
  if (q.error && !items.length) return <LoadError error={q.error} onRetry={() => void q.refetch()} />;
  if (!items.length) return <Typography.Text type="secondary">{t("还没有总结")}</Typography.Text>;
  const s = items.find((x) => x.versionNo === picked) ?? items[0];
  const rows = FIELDS.map((f) => ({ ...f, node: value(s, f.key) })).filter((f) => f.node);
  return (
    <div data-testid="chat-summary">
      <Alert type="info" showIcon message={t("AI 生成，以原文为准")} style={{ marginBottom: 8 }} />
      <Space wrap style={{ marginBottom: 8 }}>
        {items.length > 1 ? (
          <Select
            size="small"
            aria-label={t("总结版本")}
            value={s.versionNo}
            style={{ minWidth: 110 }}
            options={items.map((x, i) => ({ value: x.versionNo!, label: i === 0 ? t("第 {{n}} 版（最新）", { n: x.versionNo }) : t("第 {{n}} 版", { n: x.versionNo }) }))}
            onChange={(v) => setPicked(v === items[0].versionNo ? undefined : v)}
          />
        ) : null}
        <Typography.Text type="secondary" style={{ fontSize: 12 }}>
          {t("{{time}}，覆盖到第 {{n}} 条", { time: time(s.createdAt), n: s.uptoSeq })}
        </Typography.Text>
      </Space>
      <Descriptions column={1} size="small" items={rows.map((r) => ({ key: r.key, label: r.label, children: r.node }))} />
      {s.messageRefs?.length ? (
        <Space wrap size={4}>
          <Typography.Text type="secondary" style={{ fontSize: 12 }}>
            {t("依据：")}
          </Typography.Text>
          {s.messageRefs.map((seq) => (
            <Button key={seq} size="small" type="link" style={{ padding: 0 }} disabled={!onJump} aria-label={t("跳到第 {{n}} 条", { n: seq })} onClick={() => onJump?.(seq)}>
              #{seq}
            </Button>
          ))}
        </Space>
      ) : null}
    </div>
  );
}
