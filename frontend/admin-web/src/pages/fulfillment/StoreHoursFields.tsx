import { Button, DatePicker, Form, Input, Select, Space } from "antd";
import dayjs, { type Dayjs } from "dayjs";
import { t } from "../../i18n";
import type { StoreHours } from "./virtualApi";

const DAYS = ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"] as const;

const dayLabels = (): Record<string, string> => ({
  MONDAY: t("周一"),
  TUESDAY: t("周二"),
  WEDNESDAY: t("周三"),
  THURSDAY: t("周四"),
  FRIDAY: t("周五"),
  SATURDAY: t("周六"),
  SUNDAY: t("周日"),
});

/** 表单里的一行时段：几天共用一个开始与结束时间（HH:mm）。 */
export interface HoursRow {
  days?: string[];
  open?: string;
  close?: string;
}

/** 接口形状 → 表单行：开始、结束时间相同的日子合并成一行。 */
export function toHoursRows(hours?: StoreHours): HoursRow[] {
  const rows = new Map<string, Required<HoursRow>>();
  for (const day of DAYS) {
    for (const r of hours?.weekly?.[day] ?? []) {
      const key = `${r.open}-${r.close}`;
      const row = rows.get(key) ?? { days: [], open: r.open ?? "", close: r.close ?? "" };
      row.days.push(day);
      rows.set(key, row);
    }
  }
  return [...rows.values()];
}

/** 表单行 → 接口形状；closed 为临时停业日期。 */
export function toStoreHours(rows?: HoursRow[], closed?: Dayjs[]): StoreHours {
  const weekly: Record<string, { open: string; close: string }[]> = {};
  for (const r of rows ?? []) {
    for (const day of r.days ?? []) {
      (weekly[day] ??= []).push({ open: r.open ?? "", close: r.close ?? "" });
    }
  }
  return { weekly, closedDates: (closed ?? []).map((d) => d.format("YYYY-MM-DD")).sort() };
}

export const toClosedDates = (hours?: StoreHours): Dayjs[] => (hours?.closedDates ?? []).map((d) => dayjs(d));

/** 每周时段的录入：每行选几天和起止时间，中午休息就加两行。 */
export function WeeklyHoursField({ name, label, disabled }: { name: string; label: string; disabled?: boolean }) {
  const labels = dayLabels();
  return (
    <Form.Item label={label}>
      <Form.List name={name}>
        {(fields, { add, remove }) => (
          <>
            {fields.map((f, i) => (
              <Space key={f.key} align="start" wrap>
                <Form.Item name={[f.name, "days"]} rules={[{ required: true, message: t("请选择星期") }]}>
                  <Select
                    mode="multiple"
                    aria-label={`${label} ${i + 1} ${t("星期")}`}
                    placeholder={t("星期")}
                    style={{ minWidth: 200 }}
                    maxTagCount="responsive"
                    disabled={disabled}
                    options={DAYS.map((d) => ({ value: d, label: labels[d] }))}
                  />
                </Form.Item>
                <Form.Item name={[f.name, "open"]} rules={[{ required: true, message: t("请填写开始时间") }]}>
                  <Input type="time" aria-label={`${label} ${i + 1} ${t("开始时间")}`} disabled={disabled} />
                </Form.Item>
                <Form.Item name={[f.name, "close"]} rules={[{ required: true, message: t("请填写结束时间") }]}>
                  <Input type="time" aria-label={`${label} ${i + 1} ${t("结束时间")}`} disabled={disabled} />
                </Form.Item>
                <Button type="link" onClick={() => remove(f.name)} aria-label={`${t("删除")} ${label} ${i + 1}`}>
                  {t("删除")}
                </Button>
              </Space>
            ))}
            <Button size="small" onClick={() => add({ days: [], open: "09:00", close: "18:00" })} aria-label={`${t("添加时段")} ${label}`}>
              {t("添加时段")}
            </Button>
          </>
        )}
      </Form.List>
    </Form.Item>
  );
}

/** 临时停业日期（春节、盘点等），可多选。 */
export function ClosedDatesField({ name }: { name: string }) {
  return (
    <Form.Item name={name} label={t("临时停业日期")} extra={t("停业日不计入备货时长和保留天数")}>
      <DatePicker multiple aria-label={t("临时停业日期")} style={{ width: "100%" }} />
    </Form.Item>
  );
}
