import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { Alert, App, Button, Card, Col, DatePicker, Form, Row, Select, Space, Spin, Switch, TimePicker, Typography } from "antd";
import dayjs, { type Dayjs } from "dayjs";
import { Link } from "react-router";
import { t } from "../../i18n";
import { useAttempt } from "../b2b/b2bApi";
import { LoadError } from "../b2b/LoadError";
import { chatApi, DAYS, isConflict, useChatPerms, type ChatBusinessHours, type ChatSettings } from "./chatApi";

const KEY = ["chat-settings"];
const HM = "HH:mm";
const TIMEZONES = ["Asia/Shanghai", "America/Los_Angeles", "America/New_York", "Europe/London", "UTC"];
const DATE = /^\d{4}-\d{2}-\d{2}$/;
const clock = (v: string) => dayjs(`2026-01-01T${v}`);

interface FormValues {
  shown: boolean;
  timezone: string;
  days: Record<string, { on: boolean; range?: [Dayjs, Dayjs] }>;
  holidays: string[];
}

function initial(s: ChatSettings): FormValues {
  const days: FormValues["days"] = {};
  for (const day of Object.keys(DAYS)) {
    const d = s.hours?.days?.find((x) => x.day === day);
    days[day] = { on: !!d, range: d ? [clock(d.open ?? "09:00"), clock(d.close ?? "18:00")] : [clock("09:00"), clock("18:00")] };
  }
  return { shown: !!s.hours, timezone: s.hours?.timezone ?? "Asia/Shanghai", days, holidays: s.hours?.holidays ?? [] };
}

function toHours(v: FormValues): ChatBusinessHours {
  return {
    timezone: v.timezone,
    days: Object.keys(DAYS)
      .filter((day) => v.days[day]?.on && v.days[day].range)
      .map((day) => ({ day, open: v.days[day].range![0].format(HM), close: v.days[day].range![1].format(HM) })),
    holidays: [...(v.holidays ?? [])].sort(),
  };
}

/** 不接待的日期：日历里多选（提交仍是 YYYY-MM-DD 字符串数组）。 */
function HolidayPicker({ value, onChange }: { value?: string[]; onChange?: (v: string[]) => void }) {
  return (
    <DatePicker
      multiple
      aria-label={t("不接待的日期")}
      format="YYYY-MM-DD"
      placeholder={t("在日历里点选日期")}
      value={(value ?? []).filter((d) => DATE.test(d)).map((d) => dayjs(d))}
      onChange={(ds) => onChange?.(((ds ?? []) as Dayjs[]).map((d) => d.format("YYYY-MM-DD")).sort())}
      style={{ width: "100%", maxWidth: 480 }}
    />
  );
}

function SettingsForm({ settings }: { settings: ChatSettings }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const attempt = useAttempt();
  const [form] = Form.useForm<FormValues>();
  const shown = Form.useWatch("shown", form) ?? !!settings.hours;
  const save = async () => {
    const v = { ...initial(settings), ...form.getFieldsValue(true) } as FormValues;
    const hours = v.shown ? toHours(v) : null;
    if (hours && !hours.days?.length) {
      message.error(t("至少选一天"));
      return;
    }
    try {
      const saved = await attempt("settings", { hours, version: settings.version }, (key) => chatApi.saveSettings(hours, settings.version ?? 0, key));
      qc.setQueryData(KEY, saved);
      message.success(t("已保存"));
    } catch (e) {
      if (isConflict(e)) {
        message.error(t("内容已被他人修改，刷新后重试"));
        void qc.invalidateQueries({ queryKey: KEY });
        return;
      }
      message.error(errorMessage(e, t("操作失败")));
    }
  };
  return (
    <Form<FormValues> form={form} layout="vertical" initialValues={initial(settings)} onFinish={() => void save()}>
      <Form.Item name="shown" label={t("展示人工接待时间")} valuePropName="checked" extra={t("只用于告诉买家下次有人的时间；是否有人工以坐席实际在线为准。")}>
        <Switch aria-label={t("展示人工接待时间")} />
      </Form.Item>
      {shown ? (
        <Row gutter={32}>
          <Col xs={24} lg={12}>
            <Form.Item label={t("每周接待时间")}>
              {Object.entries(DAYS).map(([day, text]) => (
                <Space key={day} style={{ display: "flex", marginBottom: 8 }}>
                  <Form.Item name={["days", day, "on"]} valuePropName="checked" noStyle>
                    <Switch size="small" aria-label={text} />
                  </Form.Item>
                  <span style={{ display: "inline-block", width: 48 }}>{text}</span>
                  <Form.Item name={["days", day, "range"]} noStyle>
                    <TimePicker.RangePicker format={HM} minuteStep={15} allowClear={false} />
                  </Form.Item>
                </Space>
              ))}
            </Form.Item>
          </Col>
          <Col xs={24} lg={12}>
            <Form.Item name="timezone" label={t("时区")} rules={[{ required: true }]}>
              <Select showSearch style={{ maxWidth: 320 }} options={TIMEZONES.map((value) => ({ value, label: value }))} />
            </Form.Item>
            <Form.Item name="holidays" label={t("不接待的日期")} extra={t("在日历里点选，可选多天；再点一次取消")}>
              <HolidayPicker />
            </Form.Item>
          </Col>
        </Row>
      ) : null}
      <Button type="primary" htmlType="submit">
        {t("保存")}
      </Button>
    </Form>
  );
}

/** 聊天设置（chat:manage）：接待时间与节假日。等待秒数、接待上限等是系统参数 chat.*。 */
export function ChatSettingsPage() {
  const perms = useChatPerms();
  const settings = useQuery({ queryKey: KEY, queryFn: chatApi.settings, staleTime: 0, refetchOnWindowFocus: false });
  return (
    <div>
      <Typography.Title level={4} style={{ marginTop: 0 }}>
        {t("聊天设置")}
      </Typography.Title>
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 12 }}
        message={t("等待接起的秒数、每人接待上限、离线判定等在系统参数 chat.* 里调整，改动记审计。")}
        action={perms.canConfig ? <Link to="/system/config">{t("参数与功能开关")}</Link> : null}
      />
      {settings.error ? <LoadError error={settings.error} onRetry={() => void settings.refetch()} /> : null}
      {settings.data ? (
        <Card>
          <SettingsForm key={settings.data.version} settings={settings.data} />
        </Card>
      ) : settings.isPending ? (
        <Spin />
      ) : null}
    </div>
  );
}
