import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Form, Input, Space, Switch, Typography } from "antd";
import { consentApi } from "./opsApi";
import { t } from "../../i18n";

/**
 * 内容与通知 / 同意层（CMP 配置，管理后台 #15，变更 iteration-5 #531；权限 privacy:handle）。
 * 文案留空 = 买家站内置文案（与上线时一致）；文案一改服务端自动升文案版本，已做过选择的访客会被重新询问。
 */
export function ConsentConfigPage() {
  const { message, modal } = App.useApp();
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["consent-config"], queryFn: consentApi.get });
  const [form] = Form.useForm<{ bannerEnabled: boolean; title: string; body: string; reason?: string }>();

  const save = (v: { bannerEnabled: boolean; title: string; body: string; reason?: string }) =>
    modal.confirm({
      title: t("保存同意层配置？"),
      content: t("改了标题或正文会升文案版本，已做过选择的访客下次访问会再看到横幅。关闭横幅不等于同意：没做过选择的访客仍按未同意处理。操作记审计。"),
      onOk: async () => {
        try {
          const r = await consentApi.update({ ...v, title: v.title ?? "", body: v.body ?? "", version: q.data!.version! });
          message.success(t("已保存，文案版本 {{textVersion}}；买家站 60 秒内生效", { textVersion: r.textVersion }));
        } catch (e) {
          message.error(errorMessage(e, t("保存失败")));
        }
        qc.invalidateQueries({ queryKey: ["consent-config"] });
      },
    });

  return (
    <Card title={t("同意层（Cookie 横幅）")} loading={q.isPending}>
      {q.data && (
        <Space direction="vertical" style={{ width: "100%", maxWidth: 720 }}>
          <Typography.Text>
            {t("当前文案版本：")}<code>{q.data.textVersion}</code>{t("（写进每条同意记录，作为同意证据）")}</Typography.Text>
          <Alert type="warning" showIcon message={t("文案改动请先经法务确认（docs/legal/review-checklist.md），只支持纯文本。")} />
          <Form
            form={form}
            layout="vertical"
            key={q.data.version}
            initialValues={{ bannerEnabled: q.data.bannerEnabled, title: q.data.title ?? "", body: q.data.body ?? "" }}
            onFinish={save}
          >
            <Form.Item label={t("显示横幅")} name="bannerEnabled" valuePropName="checked">
              <Switch aria-label={t("显示横幅")} />
            </Form.Item>
            <Form.Item label={t("标题（英文，留空用内置 “Your cookie choices”）")} name="title" rules={[{ max: 200 }]}>
              <Input />
            </Form.Item>
            <Form.Item label={t("正文（英文纯文本，留空用内置文案）")} name="body" rules={[{ max: 1500 }]}>
              <Input.TextArea rows={5} />
            </Form.Item>
            <Form.Item label={t("修改原因")} name="reason" rules={[{ max: 255 }]}>
              <Input />
            </Form.Item>
            <Button type="primary" htmlType="submit">
              {t("保存")}</Button>
          </Form>
        </Space>
      )}
    </Card>
  );
}
