import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Descriptions, Image, Input, Select, Space, Tag, Typography } from "antd";
import { Button, Modal } from "../../ui/async";
import { useState } from "react";
import { useParams } from "react-router";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { type Account, type Issue, type Post, RATIOS, TEMPLATES, type Variant, growthApi, highlight } from "./growthApi";
import { aiLabel, pauseReasonLabel, platformLabel, publishStatusLabel, statusColor, statusLabel, time } from "./labels";

/** datetime-local 的值 ↔ ISO（浏览器本地时区）。 */
const toLocal = (iso?: string | null) => {
  if (!iso) return "";
  const d = new Date(iso);
  const pad = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
};
const fromLocal = (v: string) => (v ? new Date(v).toISOString() : undefined);

/** 按平台口径估算字数（与后端 PlatformRules 一致：正文 + 空格 + 话题标签；Facebook、X 的链接放在正文末尾，X 按 23 计）。 */
export function composedLength(platform: string, text: string, hashtags: string[], linkUrl?: string | null): number {
  let n = [...text].length;
  const tags = hashtags.map((h) => `#${h}`).join(" ");
  if (tags) n += (n > 0 ? 1 : 0) + [...tags].length;
  if ((platform === "FACEBOOK" || platform === "X") && linkUrl) n += 1 + (platform === "X" ? 23 : linkUrl.length);
  return n;
}

function IssueList({ issues }: { issues: Issue[] }) {
  if (!issues.length) return null;
  return (
    <Alert
      type="error"
      showIcon
      message={t("自动检查未通过")}
      description={
        <ul style={{ margin: 0, paddingInlineStart: 18 }}>
          {issues.map((i, k) => (
            <li key={k}>
              {i.message}
              {i.matched ? <Typography.Text code>{i.matched}</Typography.Text> : null}
            </li>
          ))}
        </ul>
      }
    />
  );
}

/** 平台预览：账号、首图、正文 + 话题标签；正文链接不可点的平台显示「链接在主页」。 */
function Preview({ v, text, hashtags, account }: { v: Variant; text: string; hashtags: string[]; account?: Account }) {
  const img = v.assets?.find((a) => a.usable && a.previewUrl)?.previewUrl;
  return (
    <Card size="small" title={`${platformLabel(v.platform)} ${t("预览")}`} style={{ maxWidth: 360 }}>
      <Typography.Text strong>@{account?.handle ?? "—"}</Typography.Text>
      {img ? <Image src={img} alt="" style={{ width: "100%", marginTop: 8 }} preview={false} /> : null}
      <Typography.Paragraph style={{ whiteSpace: "pre-wrap", marginTop: 8 }}>
        {text}
        {hashtags.length ? `\n${hashtags.map((h) => `#${h}`).join(" ")}` : ""}
      </Typography.Paragraph>
      {v.limits?.clickableLink ? (
        v.linkUrl ? (
          <Typography.Text type="secondary" ellipsis>
            {v.linkUrl}
          </Typography.Text>
        ) : null
      ) : (
        <Typography.Text type="secondary">{t("链接在主页（link in bio）")}</Typography.Text>
      )}
    </Card>
  );
}

/** 发布结果（G3）：状态、平台帖子链接、失败原因；新账号预热期到点「待人工发布」时可登记人工发出的链接。 */
export function PublishResult({ v, canEdit, onDone }: { v: Variant; canEdit: boolean; onDone: () => void }) {
  const { message } = App.useApp();
  const [url, setUrl] = useState("");
  const [busy, setBusy] = useState(false);
  if (!v.publishStatus || v.publishStatus === "NONE") return null;
  const mark = async () => {
    setBusy(true);
    try {
      await growthApi.markManualPublished(v.variantId, url.trim());
      message.success(t("已登记为已发布"));
      onDone();
    } catch (e) {
      message.error(errorMessage(e, t("登记失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Descriptions size="small" column={1} title={t("发布结果")}>
      <Descriptions.Item label={t("状态")}>
        <Tag color={v.publishStatus === "PUBLISHED" ? "green" : v.publishStatus === "FAILED" ? "red" : "blue"}>
          {publishStatusLabel(v.publishStatus)}
        </Tag>
        {v.providerCode ? <Typography.Text type="secondary">{v.providerCode}</Typography.Text> : null}
      </Descriptions.Item>
      {v.externalUrl ? (
        <Descriptions.Item label={t("平台帖子")}>
          <Typography.Link href={v.externalUrl} target="_blank" rel="noreferrer">
            {v.externalUrl}
          </Typography.Link>
        </Descriptions.Item>
      ) : null}
      {v.publishedAt ? <Descriptions.Item label={t("发出时间")}>{time(v.publishedAt)}</Descriptions.Item> : null}
      {v.publishError ? (
        <Descriptions.Item label={t("失败原因")}>
          <Typography.Text type="danger">{v.publishError}</Typography.Text>
        </Descriptions.Item>
      ) : null}
      {v.publishStatus === "MANUAL_DUE" && canEdit ? (
        <Descriptions.Item label={t("人工发布")}>
          <Space.Compact>
            <Input
              aria-label={t("平台帖子链接")}
              placeholder="https://"
              value={url}
              onChange={(e) => setUrl(e.target.value)}
            />
            <Button onClick={mark} loading={busy} disabled={!url.trim().startsWith("https://")}>
              {t("登记已发布")}
            </Button>
          </Space.Compact>
        </Descriptions.Item>
      ) : null}
    </Descriptions>
  );
}

function VariantCard({
  post,
  v,
  accounts,
  canEdit,
  renderAvailable,
  onSaved,
  onRefresh,
}: {
  post: Post;
  v: Variant;
  accounts: Account[];
  canEdit: boolean;
  renderAvailable: boolean;
  onSaved: (p: Post) => void;
  onRefresh: () => void;
}) {
  const { message } = App.useApp();
  const [text, setText] = useState(v.text ?? "");
  const [hashtags, setHashtags] = useState<string[]>(v.hashtags ?? []);
  const [assetIds, setAssetIds] = useState<string[]>((v.assets ?? []).map((a) => a.assetId));
  const [accountId, setAccountId] = useState<string | undefined>(v.accountId ?? undefined);
  const [overlay, setOverlay] = useState(v.overlayText ?? "");
  const [when, setWhen] = useState(toLocal(v.scheduledAt));
  const [addId, setAddId] = useState("");
  const [template, setTemplate] = useState<string>(TEMPLATES[0]);
  const [ratio, setRatio] = useState<string>(v.limits?.ratios?.[0] ?? "1:1");
  const [busy, setBusy] = useState(false);
  const max = v.limits?.maxTextLength ?? 0;
  const length = composedLength(v.platform, text, hashtags, v.linkUrl);
  const tooLong = max > 0 && length > max;
  const dirty = text !== (v.text ?? "");
  const issues = [...(v.violations ?? []), ...(post.issues ?? []).filter((i) => i.variantId === v.variantId)];
  const positioned = dirty ? [] : issues.filter((i) => (i.start ?? -1) >= 0);
  const account = accounts.find((a) => a.accountId === accountId);
  const save = async () => {
    setBusy(true);
    try {
      onSaved(
        await growthApi.editVariant(post.postId, v.variantId, {
          version: post.version,
          accountId,
          text,
          hashtags,
          assetIds,
          overlayText: overlay,
          scheduledAt: fromLocal(when),
        }),
      );
      message.success(t("已保存"));
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    } finally {
      setBusy(false);
    }
  };
  const render = async () => {
    setBusy(true);
    try {
      const r = await growthApi.render(post.postId, v.variantId, template, ratio);
      setAssetIds((ids) => (ids.includes(r.assetId) ? ids : [...ids, r.assetId]));
      message.success(t("已出图，保存后生效"));
    } catch (e) {
      message.error(errorMessage(e, t("出图失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Card
      size="small"
      title={
        <Space>
          {platformLabel(v.platform)}
          {v.taskStatus ? <Tag>{`${t("发布任务")} ${v.taskStatus}`}</Tag> : null}
          {v.publishMode === "MANUAL" ? <Tag color="gold">{t("预热期：人工发")}</Tag> : null}
        </Space>
      }
    >
      <Space align="start" wrap size="large">
        <Space direction="vertical" style={{ width: 480 }}>
          <Select
            aria-label={`${platformLabel(v.platform)} ${t("账号")}`}
            placeholder={t("选择账号")}
            style={{ width: "100%" }}
            value={accountId}
            onChange={setAccountId}
            disabled={!canEdit}
            options={accounts
              .filter((a) => a.platform === v.platform && a.status === "ACTIVE")
              .map((a) => ({ value: a.accountId, label: `@${a.handle}${a.warmingUp ? `（${t("预热期")}）` : ""}` }))}
          />
          <Input.TextArea
            aria-label={`${platformLabel(v.platform)} ${t("文案")}`}
            rows={5}
            value={text}
            disabled={!canEdit}
            onChange={(e) => setText(e.target.value)}
          />
          <Typography.Text type={tooLong ? "danger" : "secondary"}>
            {`${length} / ${max}`}
            {tooLong ? ` ${t("超出字数上限")}` : ""}
          </Typography.Text>
          {positioned.length ? (
            <div data-testid={`highlight-${v.platform}`} style={{ whiteSpace: "pre-wrap" }}>
              {highlight(text, positioned).map((s, k) =>
                s.hit ? (
                  <mark key={k} style={{ background: "#ffccc7" }}>
                    {s.text}
                  </mark>
                ) : (
                  <span key={k}>{s.text}</span>
                ),
              )}
            </div>
          ) : null}
          <IssueList issues={issues} />
          <Select
            aria-label={`${platformLabel(v.platform)} ${t("话题标签")}`}
            mode="tags"
            placeholder={t("话题标签（不带 #）")}
            value={hashtags}
            onChange={(vals: string[]) => setHashtags(vals.map((h) => h.replace(/^#+/, "")))}
            disabled={!canEdit}
            style={{ width: "100%" }}
          />
          <Input
            aria-label={`${platformLabel(v.platform)} ${t("模板叠字")}`}
            placeholder={t("模板叠字（可空）")}
            maxLength={120}
            value={overlay}
            disabled={!canEdit}
            onChange={(e) => setOverlay(e.target.value)}
          />
          <Space wrap>
            {assetIds.map((id) => {
              const a = v.assets?.find((x) => x.assetId === id);
              return (
                <Tag
                  key={id}
                  color={a && !a.usable ? "red" : undefined}
                  closable={canEdit}
                  onClose={() => setAssetIds((ids) => ids.filter((x) => x !== id))}
                >
                  {`${t("素材")} ${id}`}
                  {a && !a.usable ? ` · ${a.reasonMessage ?? a.reason}` : ""}
                </Tag>
              );
            })}
          </Space>
          {canEdit ? (
            <Space wrap>
              <Input
                aria-label={`${platformLabel(v.platform)} ${t("添加素材 ID")}`}
                placeholder={t("素材 ID")}
                style={{ width: 160 }}
                value={addId}
                onChange={(e) => setAddId(e.target.value.trim())}
              />
              <Button
                disabled={!/^\d+$/.test(addId)}
                onClick={() => {
                  setAssetIds((ids) => (ids.includes(addId) ? ids : [...ids, addId]));
                  setAddId("");
                }}
              >
                {t("添加素材")}
              </Button>
              <Select
                aria-label={`${platformLabel(v.platform)} ${t("模板")}`}
                value={template}
                onChange={setTemplate}
                style={{ width: 130 }}
                options={TEMPLATES.map((x) => ({
                  value: x,
                  label: ({ "main-title": t("主图 + 标题"), "price-badge": t("主图 + 价格角标"), collage: t("多图拼接") })[x],
                }))}
              />
              <Select
                aria-label={`${platformLabel(v.platform)} ${t("比例")}`}
                value={ratio}
                onChange={setRatio}
                style={{ width: 90 }}
                options={RATIOS.map((x) => ({ value: x, label: x }))}
              />
              <Button onClick={render} disabled={!renderAvailable || busy}>
                {t("模板出图")}
              </Button>
            </Space>
          ) : null}
          <Space wrap>
            <Typography.Text>{t("希望发布时间")}</Typography.Text>
            <input
              aria-label={`${platformLabel(v.platform)} ${t("希望发布时间")}`}
              type="datetime-local"
              value={when}
              disabled={!canEdit}
              onChange={(e) => setWhen(e.target.value)}
            />
          </Space>
          <Descriptions size="small" column={1}>
            <Descriptions.Item label={t("短链")}>{v.shortUrl ?? "-"}</Descriptions.Item>
            <Descriptions.Item label="utm_content">{v.utmContent}</Descriptions.Item>
            <Descriptions.Item label={t("帖子链接")}>{v.linkUrl ?? t("（正文不放链接）")}</Descriptions.Item>
            <Descriptions.Item label={t("发布时间")}>{time(v.taskDueAt)}</Descriptions.Item>
          </Descriptions>
          <PublishResult v={v} canEdit={canEdit} onDone={() => onRefresh()} />
          {canEdit ? (
            <Button type="primary" onClick={save} loading={busy}>
              {t("保存变体")}
            </Button>
          ) : null}
        </Space>
        <Preview v={v} text={text} hashtags={hashtags} account={account} />
      </Space>
    </Card>
  );
}

/**
 * 渠道券码（平台 SPI 计划 G4；评审页 B13）：为每个变体生成一个专属公开码（营销中心发码，总次数上限、每人限 1），码写进变体文案；只能在草稿状态生成。
 * 券模板缺省取活动的券规则。列表显示兑换与下单次数（归到帖子）。
 */
function CouponCard({ post, canEdit, couponOn, onDone }: { post: Post; canEdit: boolean; couponOn: boolean; onDone: () => void }) {
  const { message } = App.useApp();
  const coupons = useQuery({ queryKey: ["growth-coupons", post.postId, post.version], queryFn: () => growthApi.coupons(post.postId) });
  const [templateId, setTemplateId] = useState("");
  const [busy, setBusy] = useState(false);
  const items = coupons.data?.items ?? [];
  const issue = async () => {
    setBusy(true);
    try {
      await growthApi.issueCoupons(post.postId, post.version, templateId.trim() || undefined);
      message.success(t("已生成渠道券码并写进文案"));
      onDone();
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Card size="small" title={t("渠道券")}>
      <Space direction="vertical" style={{ width: "100%" }}>
        {items.length > 0 ? (
          <Descriptions size="small" column={1}>
            {items.map((c) => (
              <Descriptions.Item key={c.variantId} label={platformLabel(c.platform ?? undefined)}>
                {t("{{code}} · 已兑换 {{n}} 次 / 上限 {{max}} · 下单 {{orders}} 笔", {
                  code: c.code,
                  n: c.redemptions,
                  max: c.maxRedemptions ?? "-",
                  orders: c.ordersUsed,
                })}
              </Descriptions.Item>
            ))}
          </Descriptions>
        ) : (
          <Typography.Text type="secondary">{t("还没有渠道券码。")}</Typography.Text>
        )}
        {canEdit ? (
          <Space wrap>
            <Input
              aria-label={t("券模板 ID")}
              placeholder={t("券模板 ID（空 = 活动的券规则）")}
              style={{ width: 260 }}
              value={templateId}
              onChange={(e) => setTemplateId(e.target.value)}
            />
            <Button disabled={!couponOn || busy} onClick={issue}>
              {t("生成渠道券码")}
            </Button>
            {!couponOn ? <Typography.Text type="secondary">{t("渠道券码未开启（开关 growth.channel-coupon）")}</Typography.Text> : null}
          </Space>
        ) : null}
      </Space>
    </Card>
  );
}

/**
 * 营销与导购 / 社媒帖子 / 编辑（平台 SPI 计划 G2）：各平台变体的文案、话题标签、素材与模板出图、预览；自动检查结果标在变体上（红线高亮）。
 * 提交审核 → 审核通过（growth:review，人工审核即执行，写入发布队列）→ 已排期；审核通过后再修改会撤出发布队列、须重新审核。
 */
export function PostEditorPage({ postId: fixedId }: { postId?: string } = {}) {
  const params = useParams();
  const postId = fixedId ?? params.postId ?? "";
  const qc = useQueryClient();
  const { message } = App.useApp();
  const { data: session } = useStaffSession();
  const perms = new Set(session?.permissions ?? []);
  const canEdit = perms.has("*") || perms.has("growth:edit");
  const canReview = perms.has("*") || perms.has("growth:review");
  const status = useQuery({ queryKey: ["growth-status"], queryFn: growthApi.status });
  const q = useQuery({ queryKey: ["growth-post", postId], queryFn: () => growthApi.post(postId), enabled: !!postId });
  const accounts = useQuery({ queryKey: ["growth-accounts"], queryFn: growthApi.accounts });
  const [when, setWhen] = useState("");
  const [rejecting, setRejecting] = useState(false);
  const [note, setNote] = useState("");
  const [busy, setBusy] = useState(false);
  const post = q.data;
  const enabled = status.data?.enabled ?? false;
  const set = (p: Post) => qc.setQueryData(["growth-post", postId], p);
  const act = async (fn: () => Promise<Post | void>, ok: string) => {
    setBusy(true);
    try {
      const p = await fn();
      if (p) set(p);
      message.success(ok);
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
      await q.refetch();
    } finally {
      setBusy(false);
    }
  };
  if (!post) return <Typography.Text>{q.isLoading ? t("加载中") : t("帖子不存在")}</Typography.Text>;
  const st = post.status;
  return (
    <Card
      title={
        <Space wrap>
          {post.title || post.topic}
          <Tag color={statusColor(st)}>{statusLabel(st)}</Tag>
          <Tag>{aiLabel(post.aiStatus)}</Tag>
        </Space>
      }
    >
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        {!enabled ? <Alert type="info" showIcon message={t("社媒帖子功能未开启（开关 growth.enabled），当前只读。")} /> : null}
        {post.reviewNote ? <Alert type="warning" showIcon message={`${t("审核意见")}：${post.reviewNote}`} /> : null}
        {st === "PAUSED" ? (
          <Alert
            type={post.resumeSuggestedAt ? "success" : "warning"}
            showIcon
            message={`${t("已暂停")}：${pauseReasonLabel(post.pauseReason)}`}
            description={
              post.resumeSuggestedAt
                ? t("引用商品已恢复可售，可以重新排期（不会自动恢复）。")
                : t("引用商品下架或无货，未发出的变体已撤出发布队列；商品恢复可售后这里会提示重新排期。")
            }
          />
        ) : null}
        <Descriptions size="small" column={2} bordered>
          <Descriptions.Item label={t("主题")}>{post.topic}</Descriptions.Item>
          <Descriptions.Item label={t("活动")}>{post.campaignCode ?? "-"}</Descriptions.Item>
          <Descriptions.Item label={t("引用商品")}>{(post.productIds ?? []).join(", ") || "-"}</Descriptions.Item>
          <Descriptions.Item label={t("排期")}>{time(post.scheduledAt)}</Descriptions.Item>
          <Descriptions.Item label={t("正文（创意）")} span={2}>
            <Typography.Paragraph style={{ whiteSpace: "pre-wrap", margin: 0 }}>{post.body ?? "-"}</Typography.Paragraph>
          </Descriptions.Item>
        </Descriptions>
        <IssueList issues={(post.issues ?? []).filter((i) => !i.variantId)} />
        {(post.variants ?? []).map((v) => (
          <VariantCard
            key={`${v.variantId}:${post.version}`}
            post={post}
            v={v}
            accounts={accounts.data ?? []}
            canEdit={canEdit && enabled && !["PUBLISHED", "ARCHIVED", "FAILED"].includes(st)}
            renderAvailable={status.data?.renderAvailable ?? false}
            onSaved={set}
            onRefresh={() => void q.refetch()}
          />
        ))}
        <CouponCard post={post} canEdit={canEdit && enabled && st === "DRAFT"} couponOn={status.data?.channelCoupon ?? false} onDone={() => void q.refetch()} />
        <Card size="small" title={t("检查、审核与排期")}>
          <Space wrap>
            <Typography.Text>{t("统一发布时间（空 = 审核通过即发）")}</Typography.Text>
            <input aria-label={t("统一发布时间")} type="datetime-local" value={when} onChange={(e) => setWhen(e.target.value)} />
            {canEdit ? (
              <Button disabled={busy} onClick={() => act(async () => {
                    await growthApi.check(postId);
                    return growthApi.post(postId);
                  }, t("已检查"))}>
                {t("自动检查")}
              </Button>
            ) : null}
            {canEdit && st === "DRAFT" ? (
              <Button type="primary" disabled={!enabled || busy} onClick={() => act(() => growthApi.submit(postId, post.version, fromLocal(when)), t("已提交审核"))}>
                {t("提交审核")}
              </Button>
            ) : null}
            {canReview && st === "IN_REVIEW" ? (
              <>
                <Button type="primary" disabled={!enabled || busy} onClick={() => act(() => growthApi.approve(postId, post.version), t("已审核通过，进入发布队列"))}>
                  {t("审核通过")}
                </Button>
                <Button danger disabled={!enabled || busy} onClick={() => setRejecting(true)}>
                  {t("驳回")}
                </Button>
              </>
            ) : null}
            {canReview && (st === "APPROVED" || st === "SCHEDULED") ? (
              <Button disabled={!enabled || busy} onClick={() => act(() => growthApi.schedule(postId, post.version, fromLocal(when)), t("已改排期"))}>
                {t("改排期")}
              </Button>
            ) : null}
            {canReview && st === "PAUSED" ? (
              <Button type="primary" disabled={!enabled || busy} onClick={() => act(() => growthApi.resume(postId, post.version, fromLocal(when)), t("已重新排期"))}>
                {t("重新排期")}
              </Button>
            ) : null}
            {canEdit && !["PUBLISHED", "ARCHIVED"].includes(st) ? (
              <Button disabled={!enabled || busy} onClick={() => act(() => growthApi.archive(postId, post.version), t("已归档"))}>
                {t("归档")}
              </Button>
            ) : null}
          </Space>
        </Card>
        <Modal
          open={rejecting}
          title={t("驳回帖子")}
          okText={t("驳回")}
          okButtonProps={{ danger: true, disabled: !note.trim() }}
          onCancel={() => setRejecting(false)}
          onOk={async () => {
            setRejecting(false);
            await act(() => growthApi.reject(postId, post.version, note.trim()), t("已驳回"));
            setNote("");
          }}
          destroyOnHidden
        >
          <Input.TextArea aria-label={t("驳回原因")} rows={3} maxLength={500} value={note} onChange={(e) => setNote(e.target.value)} />
        </Modal>
      </Space>
    </Card>
  );
}
