import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Descriptions, Drawer, Form as AntForm, Input, Select, Space, Switch, Table, Tag, Typography } from "antd";
import { useState } from "react";
import { t } from "../../i18n";
import { hasPermission } from "../../menu";
import { useStaffSession } from "../../session";
import { formatSiteTime } from "../../siteTime";
import { Button, Form, Modal } from "../../ui/async";
import { pageOf, pageParam, useUrlState } from "../../ui/useUrlState";
import { sellerApi as api, type Seller, type SellerAddress, type SellerApplication, type SellerPayout, type SellerStaff } from "./sellerApi";

const KEY = "merchant-sellers";
const PAGE = 20;
const time = (v?: string) => (v ? formatSiteTime(v) : "—");

const STATUS: Record<string, { label: string; color?: string }> = {
  ONBOARDING: { label: t("入驻中"), color: "processing" },
  ACTIVE: { label: t("经营中"), color: "success" },
  SUSPENDED: { label: t("已暂停"), color: "warning" },
  CLOSED: { label: t("已取消") },
};
const MODE: Record<string, string> = {
  CONSIGNMENT: t("联营（平台卖货，按扣点结算）"),
  MARKETPLACE: t("平台入驻（商家卖货，平台收佣金）"),
};
const APPLICATION_STATUS: Record<string, { label: string; color?: string }> = {
  SUBMITTED: { label: t("待审核"), color: "processing" },
  APPROVED: { label: t("已通过"), color: "success" },
  REJECTED: { label: t("已退回"), color: "error" },
};
const KIND: Record<string, string> = { ONBOARDING: t("首次入驻"), CHANGE: t("资料变更") };
const BUSINESS: Record<string, string> = { COMPANY: t("公司"), INDIVIDUAL: t("个人经营者") };
const DOCUMENT: Record<string, string> = {
  BUSINESS_LICENSE: t("营业执照"),
  ID_DOCUMENT: t("身份证件"),
  BRAND_AUTHORIZATION: t("品牌授权"),
  INDUSTRY_LICENSE: t("行业许可"),
  TAX_FORM: t("税务表格"),
  OTHER: t("其他材料"),
};
const ROLE: Record<string, string> = { OWNER: t("店长"), PRODUCT: t("商品运营"), SERVICE: t("订单客服"), WAREHOUSE: t("仓库发货") };
const STAFF_STATUS: Record<string, string> = { INVITED: t("未登录过"), ACTIVE: t("正常"), DISABLED: t("已停用") };
const tag = (map: Record<string, { label: string; color?: string }>, v?: string) => <Tag color={map[v ?? ""]?.color}>{map[v ?? ""]?.label ?? v}</Tag>;
const address = (a?: SellerAddress) =>
  a ? [a.contactName, a.phone, a.line1, a.line2, a.city, a.region, a.postalCode, a.country].filter(Boolean).join(" · ") : "—";

function useSubmit() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  /** 成功返回 true；失败提示后返回 false，弹窗不关。 */
  return async (run: () => Promise<unknown>, done: string) => {
    try {
      await run();
      message.success(done);
      return true;
    } catch (e) {
      message.error(errorMessage(e, t("操作失败")));
      return false;
    } finally {
      await qc.invalidateQueries({ queryKey: [KEY] });
    }
  };
}

function InviteModal({ onClose }: { onClose: () => void }) {
  const submit = useSubmit();
  const [form] = AntForm.useForm<{ sellerName: string; cooperationMode: "CONSIGNMENT" | "MARKETPLACE"; ownerEmail: string; ownerName: string }>();
  return (
    <Modal
      open
      title={t("邀请商家")}
      onCancel={onClose}
      onOk={async () => {
        const v = await form.validateFields();
        if (await submit(() => api.invite(v), t("已创建商家并发送邀请邮件"))) onClose();
      }}
    >
      <Typography.Paragraph type="secondary">{t("商家用这个邮箱收验证码登录商家后台，填写资料后由平台审核，通过后开店。")}</Typography.Paragraph>
      <Form form={form} layout="vertical" initialValues={{ cooperationMode: "CONSIGNMENT" }}>
        <Form.Item name="sellerName" label={t("商家名称")} rules={[{ required: true, whitespace: true }]}>
          <Input maxLength={128} />
        </Form.Item>
        <Form.Item name="cooperationMode" label={t("合作模式")} rules={[{ required: true }]}>
          <Select options={Object.entries(MODE).map(([value, label]) => ({ value, label }))} />
        </Form.Item>
        <Form.Item name="ownerName" label={t("店长姓名")} rules={[{ required: true, whitespace: true }]}>
          <Input maxLength={64} />
        </Form.Item>
        <Form.Item name="ownerEmail" label={t("店长邮箱")} rules={[{ required: true, type: "email" }]}>
          <Input maxLength={254} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** 填写理由后提交：退回资料、暂停、恢复、取消邀请共用。 */
function ReasonModal({ title, note, maxLength, onSubmit, onClose }: { title: string; note: string; maxLength: number; onSubmit: (reason: string) => Promise<boolean>; onClose: () => void }) {
  const [reason, setReason] = useState("");
  return (
    <Modal
      open
      title={title}
      onCancel={onClose}
      okButtonProps={{ disabled: !reason.trim() }}
      onOk={async () => {
        if (await onSubmit(reason.trim())) onClose();
      }}
    >
      <Space direction="vertical" style={{ width: "100%" }}>
        <Typography.Text type="secondary">{note}</Typography.Text>
        <Input.TextArea aria-label={t("理由")} placeholder={t("理由")} maxLength={maxLength} rows={3} value={reason} onChange={(e) => setReason(e.target.value)} />
      </Space>
    </Modal>
  );
}

function ApplicationCard({ sellerId, application: a, canReview }: { sellerId: string; application: SellerApplication; canReview: boolean }) {
  const { message, modal } = App.useApp();
  const submit = useSubmit();
  const [payout, setPayout] = useState<SellerPayout>();
  const [rejecting, setRejecting] = useState(false);
  const p = a.profile;
  const id = a.applicationId ?? "";
  const shown = payout ?? p?.payout;
  return (
    <>
      <Descriptions
        bordered
        size="small"
        column={1}
        style={{ marginBottom: 16 }}
        title={
          <Space>
            {KIND[a.kind ?? ""]}
            {tag(APPLICATION_STATUS, a.status)}
            <Typography.Text type="secondary">{time(a.submittedAt)}</Typography.Text>
          </Space>
        }
        extra={
          canReview &&
          a.status === "SUBMITTED" && (
            <Space>
              <Button onClick={() => setRejecting(true)}>{t("退回修改")}</Button>
              <Button
                type="primary"
                onClick={() =>
                  modal.confirm({
                    title: t("通过这份资料？"),
                    content: a.kind === "ONBOARDING" ? t("通过后立即开店，商家可以开始上架商品。") : t("通过后店铺名称、退货地址和收款账户按新资料生效。"),
                    onOk: () => submit(() => api.review(id, true), t("已通过")),
                  })
                }
              >
                {t("审核通过")}
              </Button>
            </Space>
          )
        }
      >
        {a.reviewNote && <Descriptions.Item label={t("审核意见")}>{a.reviewNote}</Descriptions.Item>}
        <Descriptions.Item label={t("主体")}>{`${p?.legalName ?? ""}（${BUSINESS[p?.businessType ?? ""] ?? ""}）`}</Descriptions.Item>
        <Descriptions.Item label={t("登记号")}>{p?.registrationNo ?? "—"}</Descriptions.Item>
        <Descriptions.Item label={t("店铺名称")}>{p?.shopName}</Descriptions.Item>
        <Descriptions.Item label={t("主营类目")}>{p?.categories}</Descriptions.Item>
        <Descriptions.Item label={t("联系人")}>{`${p?.contactName ?? ""} · ${p?.contactPhone ?? ""}`}</Descriptions.Item>
        <Descriptions.Item label={t("经营地址")}>{address(p?.businessAddress)}</Descriptions.Item>
        <Descriptions.Item label={t("退货地址")}>{address(p?.returnAddress)}</Descriptions.Item>
        <Descriptions.Item label={t("收款账户")}>
          {shown ? (
            <Space wrap>
              {[shown.accountHolder, shown.bankName, shown.bankCode, shown.accountNo].join(" · ")}
              {canReview && !payout && (
                <Button
                  size="small"
                  onClick={async () => {
                    try {
                      setPayout(await api.applicationPayout(id));
                    } catch (e) {
                      message.error(errorMessage(e, t("操作失败")));
                    }
                  }}
                >
                  {t("查看完整账号")}
                </Button>
              )}
            </Space>
          ) : (
            t("由支付渠道的收款账户放款")
          )}
        </Descriptions.Item>
        <Descriptions.Item label={t("资质材料")}>
          <Space direction="vertical">
            {p?.documents?.map((d) => (
              <Button
                key={d.key}
                type="link"
                size="small"
                disabled={!canReview}
                onClick={async () => {
                  // 先开窗口再取地址，否则会被浏览器当成弹窗拦截
                  const w = window.open("", "_blank");
                  try {
                    const { url } = await api.document(sellerId, d.key ?? "");
                    if (w && url) {
                      w.opener = null;
                      w.location.href = url;
                    }
                  } catch (e) {
                    w?.close();
                    message.error(errorMessage(e, t("操作失败")));
                  }
                }}
              >
                {`${DOCUMENT[d.type ?? ""] ?? d.type}：${d.fileName ?? ""}`}
              </Button>
            ))}
          </Space>
        </Descriptions.Item>
      </Descriptions>
      {rejecting && (
        <ReasonModal
          title={t("退回修改")}
          note={t("写清楚要改什么，商家会收到邮件并在商家后台看到。")}
          maxLength={500}
          onClose={() => setRejecting(false)}
          onSubmit={(note) => submit(() => api.review(id, false, note), t("已退回"))}
        />
      )}
    </>
  );
}

function SellerDrawer({ sellerId, canManage, canReview, onClose }: { sellerId: string; canManage: boolean; canReview: boolean; onClose: () => void }) {
  const submit = useSubmit();
  const [change, setChange] = useState<{ status: string; title: string; note: string; done: string }>();
  const q = useQuery({ queryKey: [KEY, "detail", sellerId], queryFn: () => api.detail(sellerId) });
  const s = q.data?.seller;
  const waiting = q.data?.staff?.some((m) => m.role === "OWNER" && m.status === "INVITED");
  return (
    <Drawer open width={860} title={s?.name ?? sellerId} loading={q.isPending} onClose={onClose}>
      {q.isError && <Alert type="error" message={errorMessage(q.error, t("加载失败"))} />}
      {s && (
        <>
          <Space wrap style={{ marginBottom: 16 }}>
            {tag(STATUS, s.status)}
            <Typography.Text>{MODE[s.cooperationMode ?? ""]}</Typography.Text>
            {canManage && s.status === "ONBOARDING" && waiting && (
              <Button onClick={() => submit(() => api.resendInvite(sellerId), t("已重新发送邀请邮件"))}>{t("重发邀请")}</Button>
            )}
            {canManage && s.status === "ONBOARDING" && (
              <Button danger onClick={() => setChange({ status: "CLOSED", title: t("取消邀请"), note: t("商家不能再登录，邮箱可以重新用来邀请。"), done: t("已取消邀请") })}>
                {t("取消邀请")}
              </Button>
            )}
            {canManage && s.status === "ACTIVE" && (
              <Button danger onClick={() => setChange({ status: "SUSPENDED", title: t("暂停商家"), note: t("商家不能再上架或修改商品，已有订单、售后和结算照常处理。"), done: t("已暂停") })}>
                {t("暂停商家")}
              </Button>
            )}
            {canManage && s.status === "SUSPENDED" && (
              <Button onClick={() => setChange({ status: "ACTIVE", title: t("恢复经营"), note: t("商家可以重新上架和修改商品。"), done: t("已恢复") })}>{t("恢复经营")}</Button>
            )}
          </Space>
          {q.data?.review && (
            <Alert
              style={{ marginBottom: 16 }}
              type={q.data.review.suspended ? "error" : q.data.review.dueSoon ? "warning" : "info"}
              showIcon
              message={
                q.data.review.suspended
                  ? t("商家没有按时确认资料，已自动暂停并下架商品。商家确认后自动恢复。")
                  : t("资料上次确认于 {{confirmed}}，下次应在 {{due}} 前确认。", { confirmed: time(q.data.review.confirmedAt), due: time(q.data.review.dueAt) })
              }
            />
          )}
          {q.data?.applications?.length ? (
            q.data.applications.map((a) => <ApplicationCard key={a.applicationId} sellerId={sellerId} application={a} canReview={canReview} />)
          ) : (
            <Alert style={{ marginBottom: 16 }} type="info" message={t("商家还没有提交资料")} />
          )}
          <Table<SellerStaff>
            rowKey="staffId"
            size="small"
            title={() => t("商家员工")}
            pagination={false}
            dataSource={q.data?.staff}
            scroll={{ x: "max-content" }}
            columns={[
              { title: t("姓名"), dataIndex: "name" },
              { title: t("邮箱"), dataIndex: "email", render: (v?: string) => v ?? "—" },
              { title: t("角色"), dataIndex: "role", render: (v: string) => ROLE[v] ?? v },
              { title: t("状态"), dataIndex: "status", render: (v: string) => STAFF_STATUS[v] ?? v },
              { title: t("最近登录"), dataIndex: "lastLoginAt", render: time },
            ]}
          />
        </>
      )}
      {change && (
        <ReasonModal
          title={change.title}
          note={change.note}
          maxLength={255}
          onClose={() => setChange(undefined)}
          onSubmit={(reason) => submit(() => api.changeStatus(sellerId, change.status, reason), change.done)}
        />
      )}
    </Drawer>
  );
}

/** 入驻商家（iteration-5 #1065）：邀请、资质审核、暂停与恢复。 */
export function SellersPage() {
  const session = useStaffSession();
  const permissions = new Set(session.data?.permissions ?? []);
  const canManage = hasPermission("merchant:manage", permissions);
  const canReview = hasPermission("merchant:review", permissions);
  const [url, setUrl] = useUrlState({ page: "1", status: "", keyword: "", pending: "", seller: "" });
  const [inviting, setInviting] = useState(false);
  const page = pageOf(url.page);
  const pendingOnly = url.pending === "1";
  const q = useQuery({
    queryKey: [KEY, "list", page, url.status, url.keyword, pendingOnly],
    queryFn: () =>
      api.list({ page, size: PAGE, status: url.status || undefined, keyword: url.keyword || undefined, pendingOnly: pendingOnly || undefined }),
  });
  return (
    <>
      <Typography.Title level={4}>{t("入驻商家")}</Typography.Title>
      <Space wrap style={{ marginBottom: 16 }}>
        <Input.Search
          allowClear
          key={url.keyword}
          defaultValue={url.keyword}
          placeholder={t("商家名称、主体或编号")}
          style={{ width: 280 }}
          onSearch={(v) => setUrl({ keyword: v.trim(), page: "1" })}
        />
        <Select
          allowClear
          aria-label={t("状态")}
          placeholder={t("全部状态")}
          style={{ width: 140 }}
          value={url.status || undefined}
          onChange={(v?: string) => setUrl({ status: v ?? "", page: "1" })}
          options={Object.entries(STATUS).map(([value, s]) => ({ value, label: s.label }))}
        />
        <Space>
          <Switch aria-label={t("只看待审核")} checked={pendingOnly} onChange={(v) => setUrl({ pending: v ? "1" : "", page: "1" })} />
          {t("只看待审核")}
        </Space>
        {canManage && (
          <Button type="primary" onClick={() => setInviting(true)}>
            {t("邀请商家")}
          </Button>
        )}
      </Space>
      {q.isError && <Alert type="error" message={errorMessage(q.error, t("加载失败"))} />}
      <Table<Seller>
        rowKey="sellerId"
        loading={q.isPending}
        dataSource={q.data?.items}
        scroll={{ x: "max-content" }}
        locale={{ emptyText: t("还没有入驻商家") }}
        pagination={{ current: page, pageSize: PAGE, total: q.data?.total, showSizeChanger: false, onChange: (p) => setUrl({ page: pageParam(p) }) }}
        columns={[
          { title: t("商家"), render: (_, r) => `${r.name ?? ""}（${r.sellerId ?? ""}）` },
          { title: t("主体"), dataIndex: "legalName", render: (v?: string) => v ?? "—" },
          { title: t("合作模式"), dataIndex: "cooperationMode", render: (v: string) => MODE[v] ?? v },
          {
            title: t("状态"),
            render: (_, r) => (
              <>
                {tag(STATUS, r.status)}
                {r.pendingApplicationId && <Tag color="processing">{t("资料待审核")}</Tag>}
              </>
            ),
          },
          { title: t("邀请时间"), dataIndex: "createdAt", render: time },
          {
            title: t("操作"),
            render: (_, r) => (
              <Button size="small" onClick={() => setUrl({ seller: r.sellerId ?? "" })}>
                {r.pendingApplicationId && canReview ? t("去审核") : t("查看")}
              </Button>
            ),
          },
        ]}
      />
      {inviting && <InviteModal onClose={() => setInviting(false)} />}
      {url.seller && <SellerDrawer sellerId={url.seller} canManage={canManage} canReview={canReview} onClose={() => setUrl({ seller: "" })} />}
    </>
  );
}
