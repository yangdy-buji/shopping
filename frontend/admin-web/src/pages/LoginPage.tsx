import { useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, Button, Card, Form, Input, QRCode, Typography } from "antd";
import { useState } from "react";
import { useLocation, useNavigate } from "react-router";
import { adminApi, type LoginResponse } from "../api";
import { t } from "../i18n";
import { BrandMark } from "../layout/BrandMark";

type Enroll = { enrollToken: string; otpauthUri: string; totpSecret: string };

/**
 * 员工登录（API 与鉴权规范 §8）：邮箱 + 密码 + 强制 TOTP。
 * 首次登录先绑定验证器（扫码或手动输入密钥），绑定成功即登录；管理员创建的初始密码须在登录后修改。
 */
export function LoginPage() {
  const navigate = useNavigate();
  const location = useLocation();
  const queryClient = useQueryClient();
  const from = (location.state as { from?: string } | null)?.from ?? "/";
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

  return (
    <div style={{ display: "grid", placeItems: "center", alignContent: "center", gap: 8, minHeight: "100vh", background: "#F5F6F8" }}>
      <BrandMark tone="light" />
      <Card title={enroll ? t("绑定动态验证码") : t("员工登录")} style={{ width: 400 }}>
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
      </Card>
    </div>
  );
}
