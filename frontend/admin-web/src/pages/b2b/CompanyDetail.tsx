import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Alert, App, Button, Card, Descriptions, Divider, Space, Spin, Table, Tag, Typography } from "antd";
import { useEffect, useState } from "react";
import { Link, useNavigate, useParams } from "react-router";
import { label } from "../../dict";
import { t } from "../../i18n";
import { AdoptDiffModal, CorrectContactModal, CorrectEmailModal, EditCompanyModal, RevertEmailModal } from "./CompanyActions";
import { LoadError } from "./LoadError";
import { AnonymizeModal } from "./OpportunityActions";
import { WebsiteLink } from "./WebsiteLink";
import { time, useB2bPerms } from "./b2bApi";
import { companyApi, type CompanyContact, type CompanyInquiry, type CompanyOpportunity } from "./companyApi";
import { DIFF_FIELD, LANGUAGE, OPP_QUEUE, OPP_SOURCE, OPP_STATUS, OPP_STATUS_COLOR, OPP_TYPE, isGone } from "./opportunityApi";

const LIST_PATH = "/b2b/companies";
const opp = (no?: string) => `/b2b/opportunities/${no}`;

type Dialog =
  | { kind: "company" }
  | { kind: "correct" | "anonymize" | "revert"; contact: CompanyContact }
  | { kind: "email"; contact: CompanyContact; email?: string }
  | { kind: "adopt"; contact: CompanyContact; inquiry: CompanyInquiry };

/** 路由壳：换公司整页重建（上一家的弹窗不带过来）。 */
export function CompanyDetailPage() {
  const { id = "" } = useParams();
  return <CompanyDetail key={id} id={id} />;
}

/** 采购商公司详情：资料、联系人（掩码，明文到商机里看）、看得到的商机与询盘。 */
export function CompanyDetail({ id }: { id: string }) {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const qc = useQueryClient();
  const perms = useB2bPerms();
  const [dialog, setDialog] = useState<Dialog>();
  const key = ["b2b-company", id];
  const q = useQuery({ queryKey: key, queryFn: () => companyApi.get(id), staleTime: 0 });
  const d = q.data;
  const lost = isGone(q.error);
  const open = !!dialog;

  useEffect(() => {
    // 正在填的弹窗先留着（它自己会提示并给返回按钮）
    if (!lost || open) return;
    message.warning(t("公司不存在，或相关商机已转走"));
    void qc.invalidateQueries({ queryKey: ["b2b-companies"] });
    navigate(LIST_PATH, { replace: true });
  }, [lost, open, message, navigate, qc]);

  if (!d)
    return (
      <Card title={t("采购商")}>
        {q.isError && !lost ? <LoadError error={q.error} onRetry={() => void q.refetch()} /> : <Spin aria-label={t("加载中")} style={{ display: "block", margin: "48px auto" }} />}
      </Card>
    );

  const refresh = () => {
    void qc.invalidateQueries({ queryKey: key });
    void qc.invalidateQueries({ queryKey: ["b2b-companies"] });
  };
  const modal = {
    onClose: () => setDialog(undefined),
    onDone: () => {
      setDialog(undefined);
      refresh();
    },
    onGone: () => {
      setDialog(undefined);
      message.warning(t("公司不存在，或相关商机已转走"));
      void qc.invalidateQueries({ queryKey: ["b2b-companies"] });
      navigate(LIST_PATH, { replace: true });
    },
  };
  const fetchLatest = async () => (await q.refetch({ throwOnError: true })).data;
  const reloadContact = (contactId?: string) => async () => (await fetchLatest())?.contacts?.find((c) => c.contactId === contactId)?.version;
  const contactOf = (contactId?: string) => (d.contacts ?? []).find((c) => c.contactId === contactId);
  const canCorrectEmail = perms.isLead && perms.canContact;

  return (
    <Card
      title={d.name || (d.anonymized ? t("已匿名化的公司") : "—")}
      extra={
        <Space wrap>
          {d.editable && <Button onClick={() => setDialog({ kind: "company" })}>{t("改公司资料")}</Button>}
          <Link to={LIST_PATH}>{t("返回列表")}</Link>
        </Space>
      }
    >
      {q.isError && !lost && <LoadError error={q.error} onRetry={() => void q.refetch()} />}
      {!d.anonymized && !d.editable && <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t("只能查看：还没有自己负责的商机（先领取），或同事有进行中的商机（由主管改）。")} />}
      <Descriptions size="small" column={{ xs: 1, sm: 2 }}>
        <Descriptions.Item label={t("国家 / 市场")}>{d.market || "—"}</Descriptions.Item>
        <Descriptions.Item label={t("网站")}>
          <WebsiteLink url={d.website} />
        </Descriptions.Item>
        <Descriptions.Item label={t("规模备注")}>
          <span style={{ whiteSpace: "pre-wrap", overflowWrap: "anywhere" }}>{d.scaleNote || "—"}</span>
        </Descriptions.Item>
        <Descriptions.Item label={t("创建时间")}>{time(d.createdAt)}</Descriptions.Item>
      </Descriptions>

      <Divider />
      <Table<CompanyContact>
        rowKey="contactId"
        size="small"
        title={() => t("联系人")}
        dataSource={d.contacts ?? []}
        pagination={false}
        scroll={{ x: "max-content" }}
        locale={{ emptyText: t("没有联系人") }}
        columns={[
          { title: t("姓名"), dataIndex: "name", render: (v?: string) => v || "—" },
          { title: t("邮箱"), dataIndex: "email", render: (v?: string) => v || "—" },
          { title: t("电话"), dataIndex: "phone", render: (v?: string) => v || "—" },
          {
            title: t("状态"),
            render: (_, c) => (c.anonymized ? <Tag>{t("已匿名化")}</Tag> : c.verified ? <Tag color="green">{t("邮箱已验证")}</Tag> : <Tag color="orange">{t("邮箱未验证")}</Tag>),
          },
          { title: t("语言"), dataIndex: "language", render: (v?: string) => label(LANGUAGE, v) },
          { title: t("最近往来"), dataIndex: "lastActivityAt", render: time },
          { title: t("最近商机"), dataIndex: "opportunityNo", render: (no?: string) => (no ? <Link to={opp(no)}>{no}</Link> : "—") },
          {
            title: t("操作"),
            render: (_, c) =>
              c.anonymized ? null : (
                <Space wrap>
                  {c.editable && (
                    <Button size="small" aria-label={t("更正联系人 {{name}}", { name: c.name ?? "" })} onClick={() => setDialog({ kind: "correct", contact: c })}>
                      {t("更正")}
                    </Button>
                  )}
                  {canCorrectEmail && (
                    <Button size="small" aria-label={t("更正邮箱 {{name}}", { name: c.name ?? "" })} onClick={() => setDialog({ kind: "email", contact: c })}>
                      {t("更正邮箱")}
                    </Button>
                  )}
                  {canCorrectEmail && c.emailRevertableUntil && (
                    <Button size="small" aria-label={t("撤销邮箱更正 {{name}}", { name: c.name ?? "" })} title={t("{{time}} 前可撤销", { time: time(c.emailRevertableUntil) })} onClick={() => setDialog({ kind: "revert", contact: c })}>
                      {t("撤销邮箱更正")}
                    </Button>
                  )}
                  {canCorrectEmail && c.opportunityNo && (
                    <Button size="small" danger aria-label={t("匿名化 {{name}}", { name: c.name ?? "" })} onClick={() => setDialog({ kind: "anonymize", contact: c })}>
                      {t("匿名化")}
                    </Button>
                  )}
                </Space>
              ),
          },
        ]}
      />
      <Typography.Text type="secondary">{t("联系方式是掩码，明文在商机里“查看联系方式”（填理由、留痕）。")}</Typography.Text>

      <Divider />
      <Table<CompanyOpportunity>
        rowKey="opportunityNo"
        size="small"
        title={() => t("商机")}
        dataSource={d.opportunities ?? []}
        pagination={{ pageSize: 10, hideOnSinglePage: true, showSizeChanger: false }}
        scroll={{ x: "max-content" }}
        locale={{ emptyText: t("没有看得到的商机") }}
        columns={[
          {
            title: t("商机号"),
            render: (_, o) => (
              <Space wrap>
                <Link to={opp(o.opportunityNo)}>{o.opportunityNo}</Link>
                {o.queue === "OTHER" && <Tag color="orange">{label(OPP_QUEUE, o.queue)}</Tag>}
              </Space>
            ),
          },
          { title: t("状态"), render: (_, o) => <Tag color={OPP_STATUS_COLOR[o.status ?? ""]}>{label(OPP_STATUS, o.status)}</Tag> },
          { title: t("负责人"), render: (_, o) => o.owner?.name ?? o.owner?.id ?? t("未分派") },
          { title: t("类型"), render: (_, o) => label(OPP_TYPE, o.type) },
          { title: t("市场"), dataIndex: "market", render: (v?: string) => v || "—" },
          { title: t("最近往来"), dataIndex: "lastActivityAt", render: time },
          { title: t("创建时间"), dataIndex: "createdAt", render: time },
        ]}
      />

      <Divider />
      <Table<CompanyInquiry>
        rowKey="inquiryNo"
        size="small"
        title={() => t("询盘")}
        dataSource={d.inquiries ?? []}
        pagination={{ pageSize: 10, hideOnSinglePage: true, showSizeChanger: false }}
        scroll={{ x: "max-content" }}
        locale={{ emptyText: t("没有看得到的询盘") }}
        columns={[
          { title: t("询盘号"), render: (_, i) => <Link to={opp(i.opportunityNo)}>{i.inquiryNo}</Link> },
          { title: t("来源 / 类型"), render: (_, i) => `${label(OPP_SOURCE, i.source)} · ${label(OPP_TYPE, i.type)}` },
          { title: t("联系人"), render: (_, i) => contactOf(i.contactId)?.name || "—" },
          { title: t("提交时"), render: (_, i) => (i.signedIn ? t("已登录") : <Tag color="orange">{t("未登录")}</Tag>) },
          {
            title: t("与联系人资料不一致"),
            render: (_, i) => {
              const c = contactOf(i.contactId);
              if (!i.diffFields?.length) return "—";
              return (
                <Space wrap>
                  <Typography.Text type="warning">{i.diffFields.map((f) => label(DIFF_FIELD, f)).join("、")}</Typography.Text>
                  {c && i.adoptable && perms.canContact && (
                    <Button size="small" aria-label={t("处理差异 {{no}}", { no: i.inquiryNo ?? "" })} onClick={() => setDialog({ kind: "adopt", contact: c, inquiry: i })}>
                      {t("处理差异")}
                    </Button>
                  )}
                </Space>
              );
            },
          },
          { title: t("提交时间"), dataIndex: "createdAt", render: time },
        ]}
      />

      {dialog?.kind === "company" && <EditCompanyModal {...modal} company={d} reload={async () => (await fetchLatest())?.version} />}
      {dialog?.kind === "correct" && <CorrectContactModal {...modal} contact={dialog.contact} reload={reloadContact(dialog.contact.contactId)} />}
      {dialog?.kind === "email" && <CorrectEmailModal {...modal} contact={dialog.contact} email={dialog.email} reload={reloadContact(dialog.contact.contactId)} />}
      {dialog?.kind === "revert" && <RevertEmailModal {...modal} contact={dialog.contact} reload={reloadContact(dialog.contact.contactId)} />}
      {dialog?.kind === "adopt" && (
        <AdoptDiffModal
          {...modal}
          contact={dialog.contact}
          inquiryNo={dialog.inquiry.inquiryNo!}
          opportunityNo={dialog.inquiry.opportunityNo!}
          diffFields={dialog.inquiry.diffFields ?? []}
          canCorrectEmail={canCorrectEmail}
          reload={reloadContact(dialog.contact.contactId)}
          onCorrectEmail={(email) => setDialog({ kind: "email", contact: dialog.contact, email })}
        />
      )}
      {dialog?.kind === "anonymize" && <AnonymizeModal no={dialog.contact.opportunityNo!} contact={dialog.contact} onClose={modal.onClose} onDone={modal.onDone} onGone={modal.onGone} />}
    </Card>
  );
}
