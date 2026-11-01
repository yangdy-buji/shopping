import { useQueryClient } from "@tanstack/react-query";
import { ApiError } from "@yuanyuan/api-client";
import { App, Button, Card, Form, Input } from "antd";
import { useNavigate } from "react-router";
import { adminApi } from "../api";

/** 修改密码：管理员创建或重置的初始密码须在首次登录后修改（至少 12 位）。 */
export function ChangePasswordPage() {
  const { message } = App.useApp();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  return (
    <Card title="修改密码" style={{ maxWidth: 480 }}>
      <Form
        layout="vertical"
        onFinish={async (v: { currentPassword: string; newPassword: string }) => {
          try {
            await adminApi.changePassword(v.currentPassword, v.newPassword);
            await queryClient.invalidateQueries({ queryKey: ["admin-session"] });
            message.success("密码已修改");
            navigate("/", { replace: true });
          } catch (e) {
            message.error(e instanceof ApiError ? e.message : "修改失败");
          }
        }}
      >
        <Form.Item label="当前密码" name="currentPassword" rules={[{ required: true, message: "请输入当前密码" }]}>
          <Input.Password autoComplete="current-password" />
        </Form.Item>
        <Form.Item label="新密码" name="newPassword" rules={[{ required: true, min: 12, message: "至少 12 位" }]}>
          <Input.Password autoComplete="new-password" />
        </Form.Item>
        <Form.Item
          label="确认新密码"
          name="confirm"
          dependencies={["newPassword"]}
          rules={[
            { required: true, message: "请再次输入新密码" },
            ({ getFieldValue }) => ({
              validator: (_, value) => (value === getFieldValue("newPassword") ? Promise.resolve() : Promise.reject(new Error("两次输入不一致"))),
            }),
          ]}
        >
          <Input.Password autoComplete="new-password" />
        </Form.Item>
        <Button type="primary" htmlType="submit">
          保存
        </Button>
      </Form>
    </Card>
  );
}
