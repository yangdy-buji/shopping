import { useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Card, Flex, Input } from "antd";
import { useEffect, useState } from "react";
import { useLocation, useNavigate } from "react-router";
import { sellerApi } from "../api";
import { t } from "../i18n";
import { LocaleSwitch } from "../SellerLayout";
import { Button, Form } from "../ui/async";
import { required } from "../ui/common";

export function LoginPage() {
  const [form] = Form.useForm<{ email: string; code: string }>();
  const [challenge, setChallenge] = useState<string>();
  const [wait, setWait] = useState(0);
  const { message } = App.useApp();
  const client = useQueryClient();
  const navigate = useNavigate();
  const from = (useLocation().state as { from?: string } | null)?.from ?? "/";

  useEffect(() => {
    if (wait <= 0) return;
    const timer = setTimeout(() => setWait(wait - 1), 1000);
    return () => clearTimeout(timer);
  }, [wait]);

  const sendCode = async () => {
    const { email } = await form.validateFields(["email"]);
    try {
      const r = await sellerApi.sendCode(email.trim());
      setChallenge(r.challengeId);
      setWait(r.cooldownSeconds ?? 60);
      message.success(t("如果这个邮箱已被邀请，验证码会在一分钟内送达"));
    } catch (e) {
      message.error(errorMessage(e, t("验证码没有发出，请重试")));
    }
  };

  return (
    <Flex vertical align="center" justify="center" gap={16} style={{ minHeight: "100vh", padding: 16, background: "#F5F6F8" }}>
      <Card style={{ width: "100%", maxWidth: 400 }}>
        <h1 className="page-title">{t("登录商家后台")}</h1>
        <Form
          form={form}
          layout="vertical"
          onFinish={async (v) => {
            if (!challenge) {
              message.warning(t("请先获取验证码"));
              return;
            }
            try {
              await sellerApi.login(challenge, v.email.trim(), v.code.trim());
              client.clear();
              navigate(from, { replace: true });
            } catch (e) {
              message.error(errorMessage(e, t("登录失败，请重试")));
            }
          }}
        >
          <Form.Item name="email" label={t("邮箱")} rules={[required, { type: "email", message: t("邮箱格式不正确") }]}>
            <Input autoComplete="email" autoFocus size="large" />
          </Form.Item>
          <Form.Item label={t("验证码")} required htmlFor="code">
            <Flex gap={8}>
              <Form.Item name="code" noStyle rules={[required]}>
                <Input id="code" inputMode="numeric" autoComplete="one-time-code" maxLength={6} size="large" />
              </Form.Item>
              <Button size="large" disabled={wait > 0} onClick={() => sendCode().catch(() => undefined)}>
                {wait > 0 ? t("{{n}} 秒后重发", { n: wait }) : t("获取验证码")}
              </Button>
            </Flex>
          </Form.Item>
          <Button type="primary" htmlType="submit" size="large" block>
            {t("登录")}
          </Button>
        </Form>
        <p className="muted" style={{ marginBottom: 0 }}>{t("目前只接受平台邀请的商家。没有收到邀请请联系平台。")}</p>
      </Card>
      <LocaleSwitch />
    </Flex>
  );
}
