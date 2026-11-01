import { Button, Card, Form, Input } from "antd";

/** 员工登录：邮箱 + 密码 + 强制 TOTP（API 与鉴权规范 §8），迭代 1 接入后端。 */
export function LoginPage() {
  return (
    <div style={{ display: "grid", placeItems: "center", minHeight: "100vh", background: "#f5f5f5" }}>
      <Card title="员工登录" style={{ width: 360 }}>
        <Form layout="vertical" disabled>
          <Form.Item label="邮箱" name="email" rules={[{ required: true, type: "email" }]}>
            <Input autoComplete="username" />
          </Form.Item>
          <Form.Item label="密码" name="password" rules={[{ required: true }]}>
            <Input.Password autoComplete="current-password" />
          </Form.Item>
          <Form.Item label="动态验证码（TOTP）" name="totp" rules={[{ required: true, len: 6 }]}>
            <Input inputMode="numeric" autoComplete="one-time-code" />
          </Form.Item>
          <Button type="primary" htmlType="submit" block>
            登录
          </Button>
        </Form>
      </Card>
    </div>
  );
}
