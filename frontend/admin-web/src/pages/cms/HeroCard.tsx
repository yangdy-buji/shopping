import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Card, Form, Input, Space, Tag, Typography } from "antd";
import { useEffect } from "react";
import { adminApi } from "../../api";
import { t as tr } from "../../i18n";
import { Button } from "../../ui/async";
import { ANNOUNCEMENT_PAGE, announcementState } from "./AnnouncementCard";
import { toLocalInput } from "./HomeConfigPage";

/**
 * 首页首屏文案（变更 iteration-5 #1045）：买家站首页大图旁的小标签、两行标题、说明与主按钮。
 * 配了并在生效时间内就整组用配置的（没填的段不显示），停用、过期或没配时买家站用内置文案。
 * 与顶部公告一样借用首页配置的接口与权限（页面 SITE、类型 HERO），只维护一条，保存即生效。
 */
interface HeroValues {
  eyebrow?: string;
  titleLine1?: string;
  titleLine2?: string;
  body?: string;
  ctaLabel?: string;
  ctaLink?: string;
  startAt?: string;
  endAt?: string;
}

const TEXT_KEYS = ["eyebrow", "titleLine1", "titleLine2", "body", "ctaLabel", "ctaLink"] as const;

const STATE = {
  none: { label: tr("未配置，买家站用内置文案"), color: "default" },
  showing: { label: tr("显示中"), color: "green" },
  scheduled: { label: tr("未到生效时间"), color: "blue" },
  expired: { label: tr("已过期，买家站用内置文案"), color: "orange" },
  off: { label: tr("已停用，买家站用内置文案"), color: "red" },
} as const;

const iso = (local?: string) => (local ? new Date(local).toISOString() : undefined);

export function HeroCard() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [form] = Form.useForm<HeroValues>();
  // 与顶部公告同一个查询（页面 SITE 的全部内容），各取各的类型
  const query = useQuery({ queryKey: ["cms-announcement"], queryFn: () => adminApi.floors(ANNOUNCEMENT_PAGE) });
  const current = (query.data ?? []).find((f) => f.type === "HERO");
  const state = announcementState(current);

  useEffect(() => {
    const c = (current?.content ?? {}) as Record<string, string | undefined>;
    form.setFieldsValue({
      ...Object.fromEntries(TEXT_KEYS.map((k) => [k, c[k]])),
      startAt: toLocalInput(current?.startAt),
      endAt: toLocalInput(current?.endAt),
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [current?.id, current?.version]);

  const refresh = () => qc.invalidateQueries({ queryKey: ["cms-announcement"] });

  const save = async (v: HeroValues) => {
    const content: Record<string, string> = {};
    for (const k of TEXT_KEYS) {
      const value = v[k]?.trim();
      if (value) content[k] = value;
    }
    const body = { page: ANNOUNCEMENT_PAGE, type: "HERO" as const, content, startAt: iso(v.startAt), endAt: iso(v.endAt) };
    try {
      const saved = current?.id
        ? await adminApi.updateFloor(current.id, { ...body, version: current.version })
        : await adminApi.createFloor(body);
      if (saved.status !== "PUBLISHED") await adminApi.publishFloor(saved.id!, saved.version ?? 0);
      message.success(tr("首屏文案已保存，买家站最多 60 秒后更新"));
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    } finally {
      await refresh();
    }
  };

  const turnOff = async () => {
    if (!current?.id) return;
    try {
      await adminApi.offlineFloor(current.id, current.version ?? 0);
      message.success(tr("首屏文案已停用，买家站最多 60 秒后恢复内置文案"));
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    } finally {
      await refresh();
    }
  };

  return (
    <Card title={tr("首屏文案")} extra={<Tag color={STATE[state].color}>{STATE[state].label}</Tag>} style={{ marginBottom: 16 }}>
      <Typography.Paragraph type="secondary">
        {tr("买家站首页大图旁的文字。保存后整组替换内置文案，没填的段不显示；写的品类和承诺要和店里实际在售的一致。")}
      </Typography.Paragraph>
      <Form form={form} layout="vertical" onFinish={save}>
        <Form.Item label={tr("小标签")} name="eyebrow">
          <Input maxLength={20} showCount />
        </Form.Item>
        <Space align="start">
          <Form.Item label={tr("标题第一行")} name="titleLine1" rules={[{ required: true, whitespace: true, message: tr("请填写标题第一行") }]}>
            <Input maxLength={40} showCount style={{ width: 280 }} />
          </Form.Item>
          <Form.Item label={tr("标题第二行（强调色）")} name="titleLine2">
            <Input maxLength={40} showCount style={{ width: 280 }} />
          </Form.Item>
        </Space>
        <Form.Item label={tr("说明")} name="body">
          <Input maxLength={120} showCount />
        </Form.Item>
        <Space align="start">
          <Form.Item label={tr("按钮文字")} name="ctaLabel" extra={tr("留空用内置文字")}>
            <Input maxLength={20} showCount />
          </Form.Item>
          <Form.Item label={tr("按钮链接")} name="ctaLink" extra={tr("站内路径（以 / 开头）或 https 地址；留空跳到首页楼层。")}>
            <Input maxLength={1024} placeholder="/c" style={{ width: 280 }} />
          </Form.Item>
        </Space>
        <div>
          <Space>
            <Form.Item label={tr("开始时间")} name="startAt" extra={tr("留空立即生效")}>
              <Input type="datetime-local" />
            </Form.Item>
            <Form.Item label={tr("结束时间")} name="endAt" extra={tr("留空长期有效")}>
              <Input type="datetime-local" />
            </Form.Item>
          </Space>
        </div>
        <Space>
          <Button type="primary" htmlType="submit">
            {tr("保存首屏文案")}
          </Button>
          {current && current.status === "PUBLISHED" && <Button onClick={turnOff}>{tr("停用首屏文案")}</Button>}
        </Space>
      </Form>
    </Card>
  );
}
