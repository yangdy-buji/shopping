import { useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Card, Input, Result } from "antd";
import { Button, Form } from "../ui/async";
import { useNavigate } from "react-router";
import { adminApi } from "../api";
import { t } from "../i18n";
import { PASSPORT_SECURITY_PATH, isPassportMode, passportConsoleUrl, useAuthConfig, useStaffSession } from "../session";

/**
 * 修改密码：管理员创建或重置的初始密码须在首次登录后修改（至少 12 位）。
 * PASSPORT 模式（变更 5-#785）：密码与两步验证在 Passport 个人账号安全页管理；只有应急账号会话仍在这里改本地密码。
 */
export function ChangePasswordPage() {
  const config = useAuthConfig();
  const session = useStaffSession();
  if (config.isPending || session.isPending) return <Card title={t("修改密码")} loading style={{ maxWidth: 480 }} />;
  if (isPassportMode(config.data) && !session.data?.breakGlass) {
    const href = passportConsoleUrl(config.data, PASSPORT_SECURITY_PATH);
    return (
      <Card title={t("修改密码")} style={{ maxWidth: 480 }}>
        <Result
          status="info"
          title={t("密码与两步验证在 Passport 管理")}
          extra={
            href && (
              <Button type="primary" href={href} target="_blank" rel="noopener noreferrer">
                {t("前往 Passport 账号安全")}</Button>
            )
          }
        />
      </Card>
    );
  }
  return <LocalChangePassword />;
}

function LocalChangePassword() {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  return (
    <Card title={t("修改密码")} style={{ maxWidth: 480 }}>
      <Form
        layout="vertical"
        onFinish={async (v: { currentPassword: string; newPassword: string }) => {
          try {
            await adminApi.changePassword(v.currentPassword, v.newPassword);
            await queryClient.invalidateQueries({ queryKey: ["admin-session"] });
            message.success(t("密码已修改"));
            navigate("/", { replace: true });
          } catch (e) {
            message.error(errorMessage(e, t("修改失败")));
          }
        }}
      >
        <Form.Item label={t("当前密码")} name="currentPassword" rules={[{ required: true, message: t("请输入当前密码") }]}>
          <Input.Password autoComplete="current-password" />
        </Form.Item>
        <Form.Item label={t("新密码")} name="newPassword" rules={[{ required: true, min: 12, message: t("至少 12 位") }]}>
          <Input.Password autoComplete="new-password" />
        </Form.Item>
        <Form.Item
          label={t("确认新密码")}
          name="confirm"
          dependencies={["newPassword"]}
          rules={[
            { required: true, message: t("请再次输入新密码") },
            ({ getFieldValue }) => ({
              validator: (_, value) => (value === getFieldValue("newPassword") ? Promise.resolve() : Promise.reject(new Error(t("两次输入不一致")))),
            }),
          ]}
        >
          <Input.Password autoComplete="new-password" />
        </Form.Item>
        <Button type="primary" htmlType="submit">
          {t("保存")}</Button>
      </Form>
    </Card>
  );
}
