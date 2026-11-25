import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Col, Descriptions, Divider, Empty, List, Row, Select, Space, Spin, Table, Tag, Tooltip, Typography } from "antd";
import { useEffect, useState } from "react";
import { Link, useNavigate, useParams } from "react-router";
import { label } from "../../dict";
import { t } from "../../i18n";
import { FollowUpModal, AnonymizeModal, MergeModal, NoteModal, ReopenModal, RevealModal, StatusModal, TransferModal, type ActionProps } from "./OpportunityActions";
import { OpportunityChatDrawer, OpportunityChatEntry } from "../chat/OpportunityChats";
import { OpportunityTimeline } from "./OpportunityTimeline";
import { AdoptDiffModal, CorrectEmailModal } from "./CompanyActions";
import { LoadError } from "./LoadError";
import { QuoteEditor } from "./QuoteEditor";
import { CONFLICT_TEXT, isConflict, time, useAttempt, useB2bPerms } from "./b2bApi";
import { downloadFile } from "./download";
import { HIDE_PLAIN_AFTER_MS, useHiddenTimeout } from "./useHiddenTimeout";
import { usePdf } from "./usePdf";
import { formatQuoteTotal, latestDraft, prefillLines } from "./quoteLines";
import {
  DIFF_FIELD,
  LANGUAGE,
  OPP_QUEUE,
  OPP_SOURCE,
  OPP_STATUS,
  OPP_STATUS_COLOR,
  OPP_TYPE,
  fileSize,
  isGone,
  oppApi,
  type ContactCardData,
  type ContactReveal,
  type Duplicate,
  type InquiryCardData,
  type InquiryFile,
  type OpportunityAction,
  type OpportunityStatus,
  type Quote,
} from "./opportunityApi";

export const LIST_PATH = "/b2b/opportunities";

/** 状态 → 迁移动作（与后端 OpportunityActionPolicy.actionOf 一致）：只列 actions 里有对应动作的目标状态。 */
const moveAction = (to: OpportunityStatus): OpportunityAction => (to === "LOST" ? "LOSE" : to === "INVALID" ? "INVALIDATE" : "ADVANCE");

type Dialog =
  | { kind: "status"; to: OpportunityStatus }
  | { kind: "reopen" | "note" | "follow" | "transfer" }
  | { kind: "merge"; source?: string }
  | { kind: "reveal" | "anonymize"; contact: ContactCardData }
  | { kind: "adopt"; contact: ContactCardData; inquiry: InquiryCardData }
  | { kind: "email"; contact: ContactCardData; email: string };
type Editing = { quote?: Quote; from?: Quote };

/** 路由壳：换商机整页重建（上一条的明文联系方式、弹窗不带过来）。 */
export function OpportunityDetailPage() {
  const { no = "" } = useParams();
  return <OpportunityDetail key={no} no={no} />;
}

/** 商机详情（设计 22-B2B 贸易站 §5.3）：左需求与报价，右时间线；按钮按后端给的 actions 显示。 */
export function OpportunityDetail({ no }: { no: string }) {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const qc = useQueryClient();
  const perms = useB2bPerms();
  const attempt = useAttempt();
  const [dialog, setDialog] = useState<Dialog>();
  const [editing, setEditing] = useState<Editing>();
  const [chat, setChat] = useState<{ id: string; seq?: number }>();
  const [claiming, setClaiming] = useState(false);
  // 明文只放这里：不进查询缓存，离开页面即丢
  const [plain, setPlain] = useState<Record<string, ContactReveal>>({});
  const key = ["b2b-opportunity", no];
  const q = useQuery({ queryKey: key, queryFn: () => oppApi.get(no), staleTime: 0 });
  const d = q.data;

  const gone = (text?: string) => {
    message.warning(text ?? t("商机不存在，或已被领取、转走"));
    void qc.invalidateQueries({ queryKey: ["b2b-opportunities"] });
    navigate(LIST_PATH, { replace: true });
  };
  const lost = isGone(q.error);
  const open = !!dialog || !!editing;
  useEffect(() => {
    // 正在填的弹窗、报价先留着（它们自己会提示并给返回按钮），没有才回列表
    if (!lost || open) return;
    message.warning(t("商机不存在，或已被领取、转走"));
    void qc.invalidateQueries({ queryKey: ["b2b-opportunities"] });
    navigate(LIST_PATH, { replace: true });
  }, [lost, open, message, navigate, qc]);

  const hidePlain = (contactId: string) => setPlain((p) => Object.fromEntries(Object.entries(p).filter(([id]) => id !== contactId)));
  useHiddenTimeout(HIDE_PLAIN_AFTER_MS, () => setPlain({}));

  const refresh = () => {
    void qc.invalidateQueries({ queryKey: key });
    void qc.invalidateQueries({ queryKey: ["b2b-opportunities"] });
  };
  const reload = async () => {
    const r = await q.refetch({ throwOnError: true });
    return r.data?.version;
  };

  if (!d)
    return (
      <Card title={no}>
        {q.isError && !lost ? <LoadError error={q.error} onRetry={() => void q.refetch()} /> : <Spin aria-label={t("加载中")} style={{ display: "block", margin: "48px auto" }} />}
      </Card>
    );

  const can = (a: OpportunityAction) => (d.actions ?? []).includes(a);
  const closeDialog = () => setDialog(undefined);
  const actionProps: ActionProps = {
    detail: d,
    onClose: closeDialog,
    onDone: () => {
      closeDialog();
      refresh();
    },
    onGone: () => gone(),
    reload,
  };
  const reloadContact = (contactId?: string) => async () => (await q.refetch({ throwOnError: true })).data?.contacts?.find((c) => c.contactId === contactId)?.version;
  // 资料变了：之前看的明文是旧的，收起
  const contactChanged = (contactId?: string) => () => {
    hidePlain(contactId!);
    actionProps.onDone();
  };
  const targets = (d.targets ?? []).filter((s) => can(moveAction(s)));
  const draft = latestDraft(d.quotes);

  const claim = async () => {
    setClaiming(true);
    try {
      await attempt("claim", d.version, (k) => oppApi.claim(no, d.version!, k));
      message.success(t("已领取，负责人是你"));
      refresh();
    } catch (e) {
      if (isGone(e)) gone(t("已被其他人领取"));
      else {
        message.error(isConflict(e) ? CONFLICT_TEXT() : errorMessage(e, t("操作失败")));
        refresh();
      }
    } finally {
      setClaiming(false);
    }
  };

  const download = async (f: InquiryFile) => {
    try {
      await downloadFile(oppApi.attachmentUrl(no, f.attachmentId!), f.fileName || "attachment");
    } catch (e) {
      message.error(isGone(e) ? t("附件不存在或已删除") : errorMessage(e, t("下载失败")));
    }
  };

  return (
    <Card
      title={
        <Space wrap>
          <span>{d.opportunityNo}</span>
          <span>
            {d.company && d.companyId ? <Link to={`/b2b/companies/${d.companyId}`}>{d.company}</Link> : (d.company ?? null)}
            {d.company && d.market ? " · " : null}
            {d.market || (d.company ? null : "—")}
          </span>
          {d.queue === "OTHER" && <Tag color="orange">{label(OPP_QUEUE, d.queue)}</Tag>}
        </Space>
      }
      extra={<Link to={LIST_PATH}>{t("返回列表")}</Link>}
    >
      {q.isError && !lost && <LoadError error={q.error} onRetry={() => void q.refetch()} />}
      {d.mergedInto && (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={
            <>
              {t("这条商机已合并到")} <Link to={`${LIST_PATH}/${d.mergedInto}`}>{d.mergedInto}</Link>
            </>
          }
        />
      )}
      <Space wrap size="middle" style={{ marginBottom: 16 }}>
        {targets.length > 0 && !can("REOPEN") ? (
          <Select<OpportunityStatus>
            aria-label={t("状态")}
            style={{ width: 130 }}
            value={d.status}
            options={[d.status!, ...targets].map((s) => ({ value: s, label: label(OPP_STATUS, s) }))}
            onChange={(to) => to !== d.status && setDialog({ kind: "status", to })}
          />
        ) : (
          <Tag color={OPP_STATUS_COLOR[d.status ?? ""]}>{label(OPP_STATUS, d.status)}</Tag>
        )}
        <span>{t("负责人：{{name}}", { name: d.owner?.name ?? t("未分派") })}</span>
        <span>
          {t("下次跟进：{{time}}", { time: time(d.nextFollowAt) })} {d.followDue && <Tag color="red">{t("已到期")}</Tag>}
        </span>
        {can("CLAIM") && (
          <Button type="primary" loading={claiming} onClick={claim}>
            {t("领取")}
          </Button>
        )}
        {can("SCHEDULE_FOLLOW_UP") && <Button onClick={() => setDialog({ kind: "follow" })}>{t("定跟进时间")}</Button>}
        {can("TRANSFER") && <Button onClick={() => setDialog({ kind: "transfer" })}>{t("转交")}</Button>}
        {can("REOPEN") && <Button onClick={() => setDialog({ kind: "reopen" })}>{t("重开")}</Button>}
        <OpportunityChatEntry no={no} onOpen={(id) => setChat({ id })} />
      </Space>
      {d.closeReason && <Alert type="info" style={{ marginBottom: 12 }} message={t("关闭原因：{{reason}}", { reason: d.closeReason })} />}
      {can("CLAIM") && !can("NOTE") && <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t("还没有负责人，领取后才能跟进。")} />}

      <Row gutter={[24, 24]}>
        <Col xs={24} lg={13}>
          <Typography.Title level={5}>{t("需求")}</Typography.Title>
          <Descriptions size="small" column={{ xs: 1, sm: 2 }}>
            <Descriptions.Item label={t("类型")}>{label(OPP_TYPE, d.type)}</Descriptions.Item>
            <Descriptions.Item label={t("来源")}>{label(OPP_SOURCE, d.source)}</Descriptions.Item>
            <Descriptions.Item label={t("创建时间")}>{time(d.createdAt)}</Descriptions.Item>
            <Descriptions.Item label={t("最近往来")}>{time(d.lastActivityAt)}</Descriptions.Item>
            <Descriptions.Item label={t("首次跟进")}>{time(d.firstFollowedAt)}</Descriptions.Item>
            {(d.mergedFrom?.length ?? 0) > 0 && <Descriptions.Item label={t("并入的商机")}>{d.mergedFrom!.join("、")}</Descriptions.Item>}
          </Descriptions>
          {(d.inquiries ?? []).length === 0 && <Empty description={t("没有询盘内容")} />}
          {(d.inquiries ?? []).map((i) => (
            <InquiryBlock
              key={i.inquiryNo}
              inquiry={i}
              onDownload={download}
              onAdopt={
                // 与后端同口径：主管，或自己负责的；明文要 b2b:contact
                perms.canContact && !d.mergedInto && (perms.isLead || (!!d.owner && d.owner.id === perms.staffId))
                  ? () => {
                      const contact = (d.contacts ?? []).find((c) => c.contactId === i.contactId);
                      if (contact && !contact.anonymized) setDialog({ kind: "adopt", contact, inquiry: i });
                    }
                  : undefined
              }
            />
          ))}

          <Divider />
          <Typography.Title level={5}>{t("联系人")}</Typography.Title>
          {(d.contacts ?? []).map((c) => (
            <ContactBlock
              key={c.contactId}
              contact={c}
              plain={c.anonymized ? undefined : plain[c.contactId!]}
              canReveal={perms.canContact && !d.mergedInto}
              canAnonymize={perms.canContact && perms.isLead}
              onReveal={() => setDialog({ kind: "reveal", contact: c })}
              onHide={() => hidePlain(c.contactId!)}
              onAnonymize={() => setDialog({ kind: "anonymize", contact: c })}
            />
          ))}

          <Divider />
          <Space wrap style={{ marginBottom: 8 }}>
            {can("QUOTE") && (
              <Button type="primary" onClick={() => setEditing({ quote: draft })}>
                {draft ? t("继续写报价") : t("写报价")}
              </Button>
            )}
            {can("NOTE") && <Button onClick={() => setDialog({ kind: "note" })}>{t("记备注")}</Button>}
          </Space>
          <QuoteTable no={no} quotes={d.quotes ?? []} onOpen={(quote) => setEditing({ quote })} />

          {perms.isLead && (
            <>
              <Divider />
              <DuplicateTable
                items={d.duplicates ?? []}
                canMerge={can("MERGE")}
                onMerge={(source) => setDialog({ kind: "merge", source })}
              />
            </>
          )}
        </Col>
        <Col xs={24} lg={11}>
          <Typography.Title level={5}>{t("时间线")}</Typography.Title>
          <OpportunityTimeline no={no} items={d.timeline ?? []} onOpenChat={(id, seq) => setChat({ id, seq })} />
        </Col>
      </Row>

      {dialog?.kind === "status" && <StatusModal {...actionProps} to={dialog.to} />}
      {dialog?.kind === "reopen" && <ReopenModal {...actionProps} />}
      {dialog?.kind === "note" && <NoteModal {...actionProps} />}
      {dialog?.kind === "follow" && <FollowUpModal {...actionProps} />}
      {dialog?.kind === "merge" && <MergeModal {...actionProps} source={dialog.source} />}
      {dialog?.kind === "transfer" && (
        <TransferModal
          {...actionProps}
          onTransferred={(staffId) => {
            closeDialog();
            message.success(t("已转交"));
            void qc.invalidateQueries({ queryKey: ["b2b-opportunities"] });
            if (perms.isLead || staffId === perms.staffId) refresh();
            else navigate(LIST_PATH, { replace: true });
          }}
        />
      )}
      {dialog?.kind === "reveal" && (
        <RevealModal no={no} contact={dialog.contact} onClose={closeDialog} onGone={() => gone()} onRevealed={(r) => setPlain((p) => ({ ...p, [r.contactId!]: r }))} />
      )}
      {dialog?.kind === "anonymize" && <AnonymizeModal no={no} contact={dialog.contact} onClose={closeDialog} onGone={() => gone()} onDone={() => { hidePlain(dialog.contact.contactId!); actionProps.onDone(); }} />}
      {dialog?.kind === "adopt" && (
        <AdoptDiffModal
          contact={dialog.contact}
          inquiryNo={dialog.inquiry.inquiryNo!}
          opportunityNo={no}
          diffFields={dialog.inquiry.diffFields ?? []}
          canCorrectEmail={perms.canContact && perms.isLead}
          reload={reloadContact(dialog.contact.contactId)}
          onCorrectEmail={(email) => setDialog({ kind: "email", contact: dialog.contact, email })}
          onClose={closeDialog}
          onDone={contactChanged(dialog.contact.contactId)}
          onGone={() => gone()}
        />
      )}
      {dialog?.kind === "email" && (
        <CorrectEmailModal
          contact={dialog.contact}
          email={dialog.email}
          reload={reloadContact(dialog.contact.contactId)}
          onClose={closeDialog}
          onDone={contactChanged(dialog.contact.contactId)}
          onGone={() => gone()}
        />
      )}
      {chat && <OpportunityChatDrawer key={`${chat.id}-${chat.seq ?? ""}`} no={no} sessionId={chat.id} seq={chat.seq} onClose={() => setChat(undefined)} />}
      {editing && (
        <QuoteEditor
          key={`${editing.quote?.quoteNo ?? "new"}-${editing.from?.quoteNo ?? ""}`}
          no={no}
          contacts={d.contacts ?? []}
          quote={editing.quote}
          from={editing.from}
          inquiryLines={editing.quote || editing.from ? [] : prefillLines(d.inquiries)}
          canQuote={can("QUOTE")}
          hasDraft={!!draft}
          onClose={() => setEditing(undefined)}
          onChanged={refresh}
          onGone={() => gone()}
          reload={reload}
          onNewVersion={(from) => setEditing({ from })}
        />
      )}
    </Card>
  );
}

function InquiryBlock({ inquiry: i, onDownload, onAdopt }: { inquiry: InquiryCardData; onDownload: (f: InquiryFile) => Promise<void>; onAdopt?: () => void }) {
  const utm = Object.entries(i.utm ?? {});
  return (
    <Card
      size="small"
      style={{ marginTop: 12 }}
      // 窄屏换行，不截断
      styles={{ header: { height: "auto", paddingBlock: 6 }, title: { whiteSpace: "normal" } }}
      title={
        <Space wrap>
          <span>{t("询盘 {{no}}", { no: i.inquiryNo ?? "" })}</span>
          <Tag>{label(OPP_SOURCE, i.source)}</Tag>
          {i.signedIn === false && <Tag color="orange">{t("提交时未登录")}</Tag>}
        </Space>
      }
      extra={<Typography.Text type="secondary">{time(i.createdAt)}</Typography.Text>}
    >
      {(i.items?.length ?? 0) > 0 && (
        <ul style={{ margin: "0 0 8px", paddingInlineStart: 18 }}>
          {i.items!.map((x, n) => (
            <li key={`${x.slug}-${n}`}>
              {x.refNo} {x.title?.zh || x.title?.en || x.slug}
            </li>
          ))}
        </ul>
      )}
      <Descriptions size="small" column={1}>
        <Descriptions.Item label={t("类型")}>{label(OPP_TYPE, i.type)}</Descriptions.Item>
        <Descriptions.Item label={t("目标市场")}>{i.market || "—"}</Descriptions.Item>
        <Descriptions.Item label={t("数量")}>{i.quantityNote || "—"}</Descriptions.Item>
        {i.productNote && <Descriptions.Item label={t("产品说明")}>{<span style={{ whiteSpace: "pre-wrap" }}>{i.productNote}</span>}</Descriptions.Item>}
        <Descriptions.Item label={t("留言")}>
          <span style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>{i.message || "—"}</span>
        </Descriptions.Item>
        <Descriptions.Item label={t("语言")}>{label(LANGUAGE, i.language)}</Descriptions.Item>
        {i.sourcePage && <Descriptions.Item label={t("来源页面")}>{i.sourcePage}</Descriptions.Item>}
        {utm.length > 0 && <Descriptions.Item label="UTM">{utm.map(([k, v]) => `${k}=${v}`).join(" · ")}</Descriptions.Item>}
        {(i.diffFields?.length ?? 0) > 0 && (
          <Descriptions.Item label={t("与联系人资料不一致")}>
            <Typography.Text type="warning">
              {t("{{fields}}（填写内容在“查看联系方式”里）", { fields: i.diffFields!.map((f) => label(DIFF_FIELD, f)).join("、") })}
            </Typography.Text>
            {onAdopt && (
              <Button size="small" style={{ marginInlineStart: 8 }} aria-label={t("处理差异 {{no}}", { no: i.inquiryNo ?? "" })} onClick={onAdopt}>
                {t("处理差异")}
              </Button>
            )}
          </Descriptions.Item>
        )}
      </Descriptions>
      {(i.attachments?.length ?? 0) > 0 && (
        <div style={{ marginTop: 8 }}>
          <Typography.Text type="warning">{t("附件未做病毒扫描，打开前请确认来源；每次下载都会留痕。")}</Typography.Text>
          <List
            size="small"
            dataSource={i.attachments}
            rowKey="attachmentId"
            renderItem={(f) => (
              <List.Item
                actions={[
                  <Button key="dl" size="small" aria-label={t("下载 {{name}}", { name: f.fileName ?? "" })} onClick={() => void onDownload(f)}>
                    {t("下载")}
                  </Button>,
                ]}
              >
                {f.fileName || "—"} <Typography.Text type="secondary">{fileSize(f.size)}</Typography.Text>
              </List.Item>
            )}
          />
        </div>
      )}
    </Card>
  );
}

function ContactBlock({ contact: c, plain, canReveal, canAnonymize, onReveal, onHide, onAnonymize }: {
  contact: ContactCardData;
  plain?: ContactReveal;
  canReveal: boolean;
  canAnonymize: boolean;
  onReveal: () => void;
  onHide: () => void;
  onAnonymize: () => void;
}) {
  const shown = plain ?? c;
  const diffs = Object.entries(plain?.diffs ?? {});
  return (
    <Card size="small" style={{ marginBottom: 12 }} data-testid={`b2b-contact-${c.contactId}`}>
      <Space wrap style={{ marginBottom: 8 }}>
        {c.primary && <Tag color="blue">{t("主联系人")}</Tag>}
        {c.anonymized ? <Tag>{t("已匿名化")}</Tag> : c.verified ? <Tag color="green">{t("邮箱已验证")}</Tag> : <Tag color="orange">{t("邮箱未验证")}</Tag>}
        {plain && <Tag color="red">{t("明文，用后请隐藏")}</Tag>}
      </Space>
      <Descriptions size="small" column={{ xs: 1, sm: 2 }}>
        <Descriptions.Item label={t("姓名")}>{shown.name || "—"}</Descriptions.Item>
        <Descriptions.Item label={t("公司")}>{shown.company || "—"}</Descriptions.Item>
        <Descriptions.Item label={t("邮箱")}>{shown.email || "—"}</Descriptions.Item>
        <Descriptions.Item label={t("电话")}>{shown.phone || "—"}</Descriptions.Item>
        <Descriptions.Item label={t("市场")}>{c.market || "—"}</Descriptions.Item>
        <Descriptions.Item label={t("语言")}>{label(LANGUAGE, c.language)}</Descriptions.Item>
      </Descriptions>
      {diffs.map(([inquiryNo, fields]) => (
        <div key={inquiryNo}>
          <Typography.Text type="warning">
            {t("询盘 {{no}} 里填写的：{{text}}", { no: inquiryNo, text: Object.entries(fields).map(([k, v]) => `${label(DIFF_FIELD, k)} ${v}`).join("；") })}
          </Typography.Text>
        </div>
      ))}
      {!c.anonymized && (
        <Space wrap style={{ marginTop: 8 }}>
          {canReveal && (plain ? <Button size="small" onClick={onHide}>{t("隐藏")}</Button> : <Button size="small" onClick={onReveal}>{t("查看联系方式")}</Button>)}
          {canAnonymize && (
            <Button size="small" danger onClick={onAnonymize}>
              {t("匿名化")}
            </Button>
          )}
        </Space>
      )}
    </Card>
  );
}

function QuoteTable({ no, quotes, onOpen }: { no: string; quotes: Quote[]; onOpen: (q: Quote) => void }) {
  const openPdf = usePdf(no);
  return (
    <Table<Quote>
      rowKey="quoteNo"
      size="small"
      title={() => t("报价")}
      dataSource={quotes}
      pagination={false}
      scroll={{ x: "max-content" }}
      locale={{ emptyText: t("还没有报价") }}
      columns={[
        {
          title: t("报价号"),
          render: (_, q) => (
            <Space wrap>
              {q.quoteNo}
              {q.opportunityNo && q.opportunityNo !== no && <Tag>{t("来自 {{no}}", { no: q.opportunityNo })}</Tag>}
            </Space>
          ),
        },
        { title: t("版本"), dataIndex: "versionNo" },
        { title: t("总计"), render: (_, q) => formatQuoteTotal(q) },
        { title: t("状态"), render: (_, q) => (q.sent ? <Tag color="green">{t("已发送 {{time}}", { time: time(q.sentAt) })}</Tag> : <Tag>{t("草稿")}</Tag>) },
        { title: t("有效期至"), dataIndex: "validUntil", render: (v?: string) => v ?? "—" },
        {
          title: t("操作"),
          render: (_, q) => (
            <Space>
              <Button size="small" aria-label={t("{{action}} {{no}}", { action: q.editable ? t("编辑") : t("查看"), no: q.quoteNo ?? "" })} onClick={() => onOpen(q)}>
                {q.editable ? t("编辑") : t("查看")}
              </Button>
              <Button size="small" aria-label={t("预览 PDF {{no}}", { no: q.quoteNo ?? "" })} onClick={() => void openPdf(q.quoteNo!)}>
                PDF
              </Button>
            </Space>
          ),
        },
      ]}
    />
  );
}

function DuplicateTable({ items, canMerge, onMerge }: { items: Duplicate[]; canMerge: boolean; onMerge: (source?: string) => void }) {
  return (
    <Table<Duplicate>
      rowKey="opportunityNo"
      size="small"
      title={() => (
        <Space>
          {t("可疑重复")}
          {canMerge && (
            <Button size="small" onClick={() => onMerge()}>
              {t("按商机号合并")}
            </Button>
          )}
        </Space>
      )}
      dataSource={items}
      pagination={false}
      scroll={{ x: "max-content" }}
      locale={{ emptyText: t("没有同联系人或同公司的其他商机") }}
      columns={[
        { title: t("商机号"), dataIndex: "opportunityNo", render: (v: string) => <Link to={`${LIST_PATH}/${v}`}>{v}</Link> },
        { title: t("公司"), dataIndex: "company", render: (v?: string) => v || "—" },
        { title: t("状态"), dataIndex: "status", render: (s: string) => <Tag color={OPP_STATUS_COLOR[s]}>{label(OPP_STATUS, s)}</Tag> },
        { title: t("依据"), render: (_, r) => (r.sameContact ? t("同一联系人") : t("同一公司")) },
        { title: t("创建时间"), dataIndex: "createdAt", render: time },
        {
          title: t("操作"),
          render: (_, r) =>
            canMerge && (
              <Tooltip title={r.status === "WON" ? t("已成交的商机不能被合并") : undefined}>
                <Button size="small" disabled={r.status === "WON"} aria-label={t("合并 {{no}} 到本条", { no: r.opportunityNo ?? "" })} onClick={() => onMerge(r.opportunityNo)}>
                  {t("合并到本条")}
                </Button>
              </Tooltip>
            ),
        },
      ]}
    />
  );
}
