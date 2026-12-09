import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Card, Form, Input, InputNumber, Modal, Select, Space, Table, Tag, Typography } from "antd";
import { Button } from "../../ui/async";
import { useEffect, useRef, useState } from "react";
import { useNavigate, useSearchParams } from "react-router";
import { t } from "../../i18n";
import { useStaffSession } from "../../session";
import { type Account, type AccountLink, PLATFORMS, growthApi } from "./growthApi";
import { linkStatusColor, linkStatusLabel, platformLabel, time } from "./labels";

type FormValues = { platform: string; handle: string; displayName?: string; dailyCap?: number; status: string };

/**
 * 营销与导购 / 社媒账号（平台 SPI 计划 G2）：官方社媒账号；新账号预热期内（sys_config growth.account.warmup-days，缺省 21 天）
 * 只允许人工发。改动需 growth:account（敏感，写审计）。
 * G3：授权管理——账号在聚合发布服务（主用 Ayrshare、备用 Zernio）上的授权。OAuth 在聚合服务的页面完成，令牌由聚合服务保管、平台不存；
 * 支持回调的（Zernio）授权后回到本页（带 link、provider、state 参数）自动完成，后台页面方式（Ayrshare Premium）授权后点「同步授权状态」。
 */
export function LinksModal({ account, canEdit, onClose }: { account: Account; canEdit: boolean; onClose: () => void }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const key = ["growth-account-links", account.accountId];
  const links = useQuery({ queryKey: key, queryFn: () => growthApi.accountLinks(account.accountId) });
  const [busy, setBusy] = useState(false);
  const connect = async (l: AccountLink) => {
    setBusy(true);
    try {
      const r = await growthApi.connectLink(account.accountId, l.providerCode);
      window.open(r.url, "_blank", "noopener");
      message.info(t("已在新窗口打开授权页面；授权完成后回到本页点「同步授权状态」"));
    } catch (e) {
      message.error(errorMessage(e, t("取授权链接失败")));
    } finally {
      setBusy(false);
    }
  };
  const sync = async () => {
    setBusy(true);
    try {
      qc.setQueryData(key, await growthApi.syncLinks(account.accountId));
      message.success(t("已同步授权状态"));
    } catch (e) {
      message.error(errorMessage(e, t("同步失败")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <Modal open title={`${t("授权管理")} · ${platformLabel(account.platform)} @${account.handle}`} onCancel={onClose} footer={null} destroyOnHidden>
      <Space direction="vertical" style={{ width: "100%" }}>
        <Typography.Text type="secondary">{t("令牌由聚合发布服务保管，平台只记录它的账号引用。主用不可用时自动改用备用。")}</Typography.Text>
        <Table<AccountLink>
          rowKey="providerCode"
          size="small"
          loading={links.isLoading}
          dataSource={links.data ?? []}
          pagination={false}
          columns={[
            {
              title: t("发布服务"),
              dataIndex: "providerName",
              render: (n: string, l) => (
                <Space>
                  {n}
                  <Tag>{l.primary ? t("主用") : t("备用")}</Tag>
                </Space>
              ),
            },
            {
              title: t("状态"),
              dataIndex: "status",
              render: (st: string, l) => (
                <Space direction="vertical" size={0}>
                  <Tag color={linkStatusColor(st)}>{linkStatusLabel(st)}</Tag>
                  {l.handle ? <Typography.Text type="secondary">@{l.handle}</Typography.Text> : null}
                  {l.lastError ? <Typography.Text type="danger">{l.lastError}</Typography.Text> : null}
                </Space>
              ),
            },
            { title: t("同步时间"), dataIndex: "checkedAt", render: time },
            {
              title: t("操作"),
              key: "op",
              render: (_, l) =>
                canEdit ? (
                  <Button size="small" disabled={!l.available || busy} onClick={() => connect(l)}>
                    {l.status === "LINKED" ? t("重新授权") : t("去授权")}
                  </Button>
                ) : null,
            },
          ]}
        />
        {canEdit ? (
          <Button onClick={sync} loading={busy}>
            {t("同步授权状态")}
          </Button>
        ) : null}
      </Space>
    </Modal>
  );
}

/**
 * 营销与导购 / 社媒账号（平台 SPI 计划 G2）：官方社媒账号；新账号预热期内（sys_config growth.account.warmup-days，缺省 21 天）
 * 只允许人工发。授权管理见 {@link LinksModal}（G3）。
 */
export function AccountsPage() {
  const qc = useQueryClient();
  const { message } = App.useApp();
  const { data: session } = useStaffSession();
  const perms = new Set(session?.permissions ?? []);
  const canEdit = perms.has("*") || perms.has("growth:account");
  const status = useQuery({ queryKey: ["growth-status"], queryFn: growthApi.status });
  const list = useQuery({ queryKey: ["growth-accounts"], queryFn: growthApi.accounts });
  const [editing, setEditing] = useState<Account | "new" | null>(null);
  const [linking, setLinking] = useState<Account | null>(null);
  const [params, setParams] = useSearchParams();
  const navigate = useNavigate();
  const handled = useRef(false);
  // 授权回调（Zernio 等）：?link=<账号 id>&provider=<code>&state=<签名>[&accountId=<聚合服务账号 id>]
  useEffect(() => {
    const accountId = params.get("link");
    const provider = params.get("provider");
    const state = params.get("state");
    if (handled.current || !accountId || !provider || !state) return;
    handled.current = true;
    growthApi
      .completeLink(accountId, provider, state, params.get("accountId") ?? undefined)
      .then(() => {
        message.success(t("授权已完成"));
      })
      .catch((e) => {
        message.error(errorMessage(e, t("授权未完成")));
      })
      .finally(() => {
        setParams({}, { replace: true });
        void qc.invalidateQueries({ queryKey: ["growth-account-links", accountId] });
      });
  }, [params, setParams, message, qc]);
  const [form] = Form.useForm<FormValues>();
  const enabled = status.data?.enabled ?? false;
  const open = (a: Account | "new") => {
    setEditing(a);
    form.setFieldsValue(
      a === "new"
        ? { platform: "PINTEREST", handle: "", displayName: "", dailyCap: 3, status: "ACTIVE" }
        : { platform: a.platform, handle: a.handle, displayName: a.displayName ?? "", dailyCap: a.dailyCap, status: a.status },
    );
  };
  const save = async () => {
    const v = await form.validateFields();
    try {
      if (editing === "new") await growthApi.createAccount(v);
      else if (editing) await growthApi.updateAccount(editing.accountId, { ...v, version: editing.version });
      setEditing(null);
      await qc.invalidateQueries({ queryKey: ["growth-accounts"] });
      message.success(t("已保存"));
    } catch (e) {
      message.error(errorMessage(e, t("保存失败")));
    }
  };
  return (
    <Card
      title={t("社媒账号")}
      extra={
        canEdit ? (
          <Button type="primary" disabled={!enabled} onClick={() => open("new")}>
            {t("添加账号")}
          </Button>
        ) : null
      }
    >
      <Space direction="vertical" size={16} style={{ width: "100%" }}>
        {status.data && !enabled ? (
          <Alert type="info" showIcon message={t("社媒帖子功能未开启（开关 growth.enabled），当前只读。")} />
        ) : null}
        <Table<Account>
          size="middle"
          sticky={{ offsetHeader: 56 }}
          scroll={{ x: "max-content", y: "calc(100vh - 344px)" }}
          rowKey="accountId"
          loading={list.isLoading}
          dataSource={list.data ?? []}
          pagination={false}
          columns={[
            { title: t("平台"), dataIndex: "platform", render: platformLabel },
            { title: t("账号"), dataIndex: "handle", render: (h: string) => `@${h}` },
            { title: t("名称"), dataIndex: "displayName" },
            { title: t("每日上限"), dataIndex: "dailyCap" },
            {
              title: t("状态"),
              dataIndex: "status",
              render: (s: string, r) => (
                <Space>
                  <Tag color={s === "ACTIVE" ? "green" : "default"}>{s === "ACTIVE" ? t("启用") : t("停用")}</Tag>
                  {r.warmingUp ? <Tag color="gold">{t("预热期")}</Tag> : null}
                </Space>
              ),
            },
            { title: t("预热截止"), dataIndex: "warmupUntil", render: time },
            {
              title: t("操作"),
              key: "op",
              render: (_, r) => (
                <Space size={0}>
                  {canEdit ? (
                    <Button type="link" size="small" disabled={!enabled} onClick={() => open(r)}>
                      {t("修改")}
                    </Button>
                  ) : null}
                  <Button type="link" size="small" onClick={() => setLinking(r)}>
                    {t("授权管理")}
                  </Button>
                  {r.platform === "INSTAGRAM" || r.platform === "TIKTOK" ? (
                    <Button type="link" size="small" onClick={() => navigate(`/growth/accounts/${r.accountId}/bio`)}>
                      {t("主页链接")}
                    </Button>
                  ) : null}
                </Space>
              ),
            },
          ]}
        />
        {linking ? <LinksModal account={linking} canEdit={canEdit && enabled} onClose={() => setLinking(null)} /> : null}
        <Modal open={editing !== null} title={editing === "new" ? t("添加账号") : t("修改账号")} onCancel={() => setEditing(null)} onOk={save} destroyOnHidden>
          <Form form={form} layout="vertical">
            <Form.Item name="platform" label={t("平台")} rules={[{ required: true }]}>
              <Select disabled={editing !== "new"} options={PLATFORMS.map((p) => ({ value: p, label: platformLabel(p) }))} />
            </Form.Item>
            <Form.Item name="handle" label={t("账号名（不带 @）")} rules={[{ required: true, message: t("请填写账号名") }]}>
              <Input maxLength={64} />
            </Form.Item>
            <Form.Item name="displayName" label={t("名称")}>
              <Input maxLength={128} />
            </Form.Item>
            <Form.Item name="dailyCap" label={t("每日上限")}>
              <InputNumber min={1} max={50} />
            </Form.Item>
            <Form.Item name="status" label={t("状态")}>
              <Select
                options={[
                  { value: "ACTIVE", label: t("启用") },
                  { value: "DISABLED", label: t("停用") },
                ]}
              />
            </Form.Item>
          </Form>
        </Modal>
      </Space>
    </Card>
  );
}
