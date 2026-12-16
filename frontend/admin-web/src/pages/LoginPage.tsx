import { useQueryClient } from "@tanstack/react-query";
import { errorMessage, passportStartUrl } from "@yuanyuan/api-client";
import { Alert, Button, Card, Collapse, Form, Input, QRCode, Spin, Typography } from "antd";
import { useState } from "react";
import { useLocation, useNavigate, useSearchParams } from "react-router";
import { adminApi, type LoginResponse } from "../api";
import { t } from "../i18n";
import { BrandMark } from "../layout/BrandMark";
import { RehearsalBanner } from "../layout/RehearsalBanner";
import { PASSPORT_SECURITY_PATH, isPassportMode, passportConsoleUrl, useAuthConfig } from "../session";

type Enroll = { enrollToken: string; otpauthUri: string; totpSecret: string };

/** Passport 登录回调失败时 /login?error= 的错误码（PassportLoginController / PassportOidc）。 */
function callbackErrorText(code: string): string {
  switch (code) {
    case "state_invalid":
      return t("登录请求已失效（可能已超时或在别的窗口打开），请重新登录。");
    case "token_invalid":
      return t("Passport 登录未完成或返回的凭证无效，请重新登录。");
    case "mfa_required":
      return t("登录管理后台须在 Passport 完成两步验证，请开启两步验证后重新登录。");
    case "not_member":
      return t("你当前登录的 Passport 账号没有本管理后台的访问权限。请联系管理员开通，或在 Passport 退出后换有权限的账号登录。");
    case "account_disabled":
      return t("你的员工账号已停用或无法关联，请联系管理员。");
    case "passport_unavailable":
      return t("Passport 暂时不可用，请稍后重试。");
    case "session_revoked":
      return t("登录期间你的账号或权限发生了变化，请重新登录。");
    case "rate_limited":
      return t("登录尝试过于频繁，请稍后再试。");
    default:
      return t("登录失败，请重新登录。");
  }
}

/**
 * 员工登录（API 与鉴权规范 §8）：邮箱 + 密码 + 强制 TOTP。
 * 首次登录先绑定验证器（扫码或手动输入密钥），绑定成功即登录；管理员创建的初始密码须在登录后修改。
 *
 * PASSPORT 模式（变更 5-#785）：只显示“使用 Passport 登录”（跳 start，登录后回到原目标）；开放应急登录时另有折叠的本地表单，
 * 仅应急账号可用。Passport 回调失败回到 /login?error=<code>，显示对应说明。取不到登录方式时显示错误与重试，不默认显示本地表单。
 */
export function LoginPage() {
  const config = useAuthConfig();
  const [params] = useSearchParams();
  const location = useLocation();
  const from = (location.state as { from?: string } | null)?.from ?? "/";
  const callbackError = params.get("error");
  const passport = isPassportMode(config.data);

  return (
    <div style={{ display: "grid", placeItems: "center", alignContent: "center", gap: 8, minHeight: "100vh", background: "#F5F6F8" }}>
      <RehearsalBanner />
      <BrandMark tone="light" />
      {config.isPending ? (
        <Card style={{ width: 400 }}>
          <Spin description={t("加载中")}>
            <div style={{ minHeight: 80 }} />
          </Spin>
        </Card>
      ) : config.isError ? (
        // 取不到登录方式时不猜（PASSPORT 部署里本地表单只对应急账号有效），给出重试
        <Card title={t("员工登录")} style={{ width: 400 }}>
          <Alert type="error" message={t("无法获取登录方式，请检查网络后重试。")} showIcon style={{ marginBottom: 16 }} />
          <Button block loading={config.isFetching} onClick={() => void config.refetch()}>
            {t("重试")}</Button>
        </Card>
      ) : passport ? (
        <Card title={t("员工登录")} style={{ width: 400 }}>
          {callbackError && <Alert type="error" message={callbackErrorText(callbackError)} showIcon style={{ marginBottom: 16 }} />}
          <Button type="primary" block href={passportStartUrl(from)}>
            {t("使用 Passport 登录")}</Button>
          {/* 无权 / 已停用时 Passport 会话仍在，再点登录会被同一账号再次拒绝：给出去 Passport 退出、换账号的入口 */}
          {(callbackError === "not_member" || callbackError === "account_disabled") && passportConsoleUrl(config.data, PASSPORT_SECURITY_PATH) && (
            <Button block style={{ marginTop: 8 }} href={passportConsoleUrl(config.data, PASSPORT_SECURITY_PATH)} target="_blank" rel="noopener noreferrer">
              {t("前往 Passport 切换账号")}</Button>
          )}
          {config.data?.breakGlass && (
            <Collapse
              ghost
              style={{ marginTop: 16 }}
              items={[
                {
                  key: "break-glass",
                  label: t("应急登录"),
                  children: (
                    <>
                      <Typography.Paragraph type="secondary">{t("仅限 Passport 不可用时使用应急账号登录；每次登录都会记审计并通知管理员。")}</Typography.Paragraph>
                      <LocalLogin from={from} />
                    </>
                  ),
                },
              ]}
            />
          )}
        </Card>
      ) : (
        <LocalLogin from={from} card />
      )}
    </div>
  );
}

/** 本地登录表单（LOCAL 模式的员工登录；PASSPORT 模式下的应急登录）。 */
function LocalLogin({ from, card = false }: { from: string; card?: boolean }) {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [error, setError] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [enroll, setEnroll] = useState<Enroll>();

  async function done(r: LoginResponse) {
    if (r.status === "MFA_ENROLL_REQUIRED") {
      setEnroll({ enrollToken: r.enrollToken!, otpauthUri: r.otpauthUri!, totpSecret: r.totpSecret! });
      return;
    }
    queryClient.setQueryData(["admin-session"], r.session);
    navigate(r.session?.mustChangePassword ? "/account/password" : from, { replace: true });
  }

  async function run(action: () => Promise<void>) {
    setBusy(true);
    setError(undefined);
    try {
      await action();
    } catch (e) {
      setError(errorMessage(e, t("登录失败，请稍后重试")));
    } finally {
      setBusy(false);
    }
  }

  const body = (
    <>
        {error && <Alert type="error" message={error} showIcon style={{ marginBottom: 16 }} />}
        {!enroll ? (
          <Form
            layout="vertical"
            onFinish={(v: { email: string; password: string; totp?: string }) => run(async () => done(await adminApi.login(v.email, v.password, v.totp)))}
          >
            <Form.Item label={t("邮箱")} name="email" rules={[{ required: true, type: "email", message: t("请输入邮箱") }]}>
              <Input autoComplete="username" />
            </Form.Item>
            <Form.Item label={t("密码")} name="password" rules={[{ required: true, message: t("请输入密码") }]}>
              <Input.Password autoComplete="current-password" />
            </Form.Item>
            <Form.Item label={t("动态验证码（TOTP）")} name="totp" extra={t("首次登录可留空，下一步绑定验证器")}>
              <Input inputMode="numeric" autoComplete="one-time-code" maxLength={6} />
            </Form.Item>
            <Button type="primary" htmlType="submit" block loading={busy}>
              {t("登录")}</Button>
          </Form>
        ) : (
          <Form layout="vertical" onFinish={(v: { totp: string }) => run(async () => done(await adminApi.enroll(enroll.enrollToken, v.totp)))}>
            <Typography.Paragraph>{t("用验证器 App（如 Google Authenticator、1Password）扫描二维码，再输入显示的 6 位验证码。")}</Typography.Paragraph>
            <div style={{ display: "flex", justifyContent: "center", marginBottom: 12 }}>
              <QRCode value={enroll.otpauthUri} aria-label={t("TOTP 绑定二维码")} />
            </div>
            <Typography.Paragraph>
              {t("无法扫码时手动输入密钥：")}<Typography.Text code copyable>{enroll.totpSecret}</Typography.Text>
            </Typography.Paragraph>
            <Form.Item label={t("6 位验证码")} name="totp" rules={[{ required: true, len: 6, message: t("请输入 6 位验证码") }]}>
              <Input inputMode="numeric" autoComplete="one-time-code" maxLength={6} />
            </Form.Item>
            <Button type="primary" htmlType="submit" block loading={busy}>
              {t("绑定并登录")}</Button>
          </Form>
        )}
    </>
  );
  return card ? (
    <Card title={enroll ? t("绑定动态验证码") : t("员工登录")} style={{ width: 400 }}>
      {body}
    </Card>
  ) : (
    body
  );
}
