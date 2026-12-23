import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage } from "@yuanyuan/api-client";
import { App, Card, Form, Input, Space, Tag, Typography } from "antd";
import { useEffect } from "react";
import { adminApi, type FloorItem } from "../../api";
import { t as tr } from "../../i18n";
import { Button } from "../../ui/async";
import { toLocalInput } from "./HomeConfigPage";

/**
 * 全站顶部公告（变更 iteration-5 #1044）：买家站页面最上方的一行公告。配了并在生效时间内就显示，停用、过期或没配就不显示公告条。
 * 借用首页配置的接口与权限（页面 SITE、类型 ANNOUNCEMENT），同一时间只维护一条；保存即生效（新建后自动发布），买家站最多 60 秒后更新。
 */
export const ANNOUNCEMENT_PAGE = "SITE";
export const ANNOUNCEMENT_MAX = 80;

interface AnnouncementValues {
  text?: string;
  link?: string;
  startAt?: string;
  endAt?: string;
}

type State = "none" | "showing" | "scheduled" | "expired" | "off";

export function announcementState(f: FloorItem | undefined, now: Date = new Date()): State {
  if (!f) return "none";
  if (f.status !== "PUBLISHED") return "off";
  if (f.startAt && new Date(f.startAt) > now) return "scheduled";
  if (f.endAt && new Date(f.endAt) <= now) return "expired";
  return "showing";
}

const STATE: Record<State, { label: string; color: string }> = {
  none: { label: tr("未配置，买家站不显示公告条"), color: "default" },
  showing: { label: tr("显示中"), color: "green" },
  scheduled: { label: tr("未到生效时间"), color: "blue" },
  expired: { label: tr("已过期，买家站不显示"), color: "orange" },
  off: { label: tr("已停用，买家站不显示"), color: "red" },
};

function values(f: FloorItem | undefined): AnnouncementValues {
  const c = (f?.content ?? {}) as { text?: string; link?: string };
  return { text: c.text, link: c.link, startAt: toLocalInput(f?.startAt), endAt: toLocalInput(f?.endAt) };
}

const iso = (local?: string) => (local ? new Date(local).toISOString() : undefined);

export function AnnouncementCard() {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [form] = Form.useForm<AnnouncementValues>();
  const query = useQuery({ queryKey: ["cms-announcement"], queryFn: () => adminApi.floors(ANNOUNCEMENT_PAGE) });
  const current = (query.data ?? []).find((f) => f.type === "ANNOUNCEMENT");
  const state = announcementState(current);

  // 读到（或保存后重新读到）服务端的值就回填表单
  useEffect(() => {
    form.setFieldsValue(values(current));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [current?.id, current?.version]);

  const refresh = () => qc.invalidateQueries({ queryKey: ["cms-announcement"] });

  const save = async (v: AnnouncementValues) => {
    const link = v.link?.trim();
    const body = {
      page: ANNOUNCEMENT_PAGE,
      type: "ANNOUNCEMENT" as const,
      content: { text: v.text?.trim(), ...(link ? { link } : {}) },
      startAt: iso(v.startAt),
      endAt: iso(v.endAt),
    };
    try {
      const saved = current?.id
        ? await adminApi.updateFloor(current.id, { ...body, version: current.version })
        : await adminApi.createFloor(body);
      // 新建的是草稿、停用过的是已下线：保存后直接发布，运营不用再点一次
      if (saved.status !== "PUBLISHED") await adminApi.publishFloor(saved.id!, saved.version ?? 0);
      message.success(tr("公告已保存，买家站最多 60 秒后更新"));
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
      message.success(tr("公告已停用，买家站最多 60 秒后不再显示"));
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    } finally {
      await refresh();
    }
  };

  return (
    <Card title={tr("顶部公告")} extra={<Tag color={STATE[state].color}>{STATE[state].label}</Tag>} style={{ marginBottom: 16 }}>
      <Typography.Paragraph type="secondary">
        {tr("显示在买家站每个页面最上方的一行文字（结算与支付页不显示）。没有生效的公告时，买家站不显示公告条。")}
      </Typography.Paragraph>
      <Form form={form} layout="vertical" onFinish={save}>
        <Form.Item
          label={tr("公告文字")}
          name="text"
          rules={[{ required: true, whitespace: true, message: tr("请填写公告文字") }]}
        >
          <Input maxLength={ANNOUNCEMENT_MAX} showCount placeholder={tr("如：春节期间照常发货")} />
        </Form.Item>
        <Form.Item label={tr("链接（可选）")} name="link" extra={tr("站内路径（以 / 开头）或 https 地址；填了以后整句可点。")}>
          <Input maxLength={1024} placeholder="/help/shipping" />
        </Form.Item>
        <Space>
          <Form.Item label={tr("开始时间")} name="startAt" extra={tr("留空立即生效")}>
            <Input type="datetime-local" />
          </Form.Item>
          <Form.Item label={tr("结束时间")} name="endAt" extra={tr("留空长期有效")}>
            <Input type="datetime-local" />
          </Form.Item>
        </Space>
        <div>
          <Space>
            <Button type="primary" htmlType="submit">
              {tr("保存公告")}
            </Button>
            {current && current.status === "PUBLISHED" && <Button onClick={turnOff}>{tr("停用公告")}</Button>}
          </Space>
        </div>
      </Form>
    </Card>
  );
}
