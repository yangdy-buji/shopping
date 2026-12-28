const DAYS = ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"];

/** 营业时间按相同时段合并相邻的星期：周一至周五 09:00-18:00。没有时段的日子不列（休息）。 */
export function hoursText(hours: Record<string, string[]> | undefined, dayName: (day: number) => string, to: string): string[] {
  const out: string[] = [];
  let from = 0;
  const key = (i: number) => (hours?.[DAYS[i]!] ?? []).join(" ");
  for (let i = 1; i <= DAYS.length; i++) {
    if (i < DAYS.length && key(i) === key(from)) continue;
    if (key(from)) out.push(`${dayName(from)}${i - 1 > from ? `${to}${dayName(i - 1)}` : ""} ${key(from)}`);
    from = i;
  }
  return out;
}

/** 星期几的短名；2024-01-01 是周一。 */
export function dayNameOf(locale: string): (day: number) => string {
  return (i) => new Date(Date.UTC(2024, 0, 1 + i)).toLocaleDateString(locale, { weekday: "short", timeZone: "UTC" });
}
