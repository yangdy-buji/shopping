import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { Button, Checkbox, DatePicker, Form, Input, Pagination, Select, Space, Typography } from "antd";
import type { Dayjs } from "dayjs";
import { useState } from "react";
import { t } from "../../i18n";
import { LoadError } from "../b2b/LoadError";
import { chatApi, STATUS, type ChatSession, type HistoryFilter } from "./chatApi";
import { SessionList } from "./SessionList";

const SIZE = 20;

interface Query {
  keyword?: string;
  status?: string;
  range?: [Dayjs | null, Dayjs | null] | null;
  needsFollowup?: boolean;
  mine?: boolean;
}

/** 历史会话：按掩码文关键词、状态、时间找；没有 chat:manage 只有自己接待过的（后端限定）。 */
export function HistoryList({ canManage, selected, onSelect }: { canManage: boolean; selected?: string; onSelect: (s: ChatSession) => void }) {
  const [filter, setFilter] = useState<HistoryFilter>({ page: 1, size: SIZE });
  const list = useQuery({ meta: { silentError: true }, queryKey: ["chat-history", filter], queryFn: () => chatApi.history(filter), placeholderData: keepPreviousData });
  return (
    <div>
      <Form<Query>
        layout="vertical"
        size="small"
        onFinish={(v) =>
          setFilter({
            keyword: v.keyword?.trim(),
            status: v.status,
            from: v.range?.[0]?.startOf("day").toISOString(),
            to: v.range?.[1]?.add(1, "day").startOf("day").toISOString(),
            needsFollowup: v.needsFollowup,
            mine: v.mine,
            page: 1,
            size: SIZE,
          })
        }
      >
        <Form.Item name="keyword" label={t("关键词")} extra={t("按掩码后的内容搜，邮箱与电话搜不到")}>
          <Input maxLength={100} allowClear />
        </Form.Item>
        <Form.Item name="status" label={t("状态")}>
          <Select allowClear options={Object.entries(STATUS).map(([value, text]) => ({ value, label: text }))} />
        </Form.Item>
        <Form.Item name="range" label={t("最后往来")}>
          <DatePicker.RangePicker style={{ width: "100%" }} allowEmpty={[true, true]} />
        </Form.Item>
        <Space wrap style={{ marginBottom: 8 }}>
          <Form.Item name="needsFollowup" valuePropName="checked" noStyle>
            <Checkbox>{t("待跟进")}</Checkbox>
          </Form.Item>
          {canManage ? (
            <Form.Item name="mine" valuePropName="checked" noStyle>
              <Checkbox>{t("只看我接待的")}</Checkbox>
            </Form.Item>
          ) : null}
          <Button type="primary" htmlType="submit">
            {t("查询")}
          </Button>
        </Space>
      </Form>
      {list.error ? <LoadError error={list.error} onRetry={() => void list.refetch()} /> : null}
      <SessionList items={list.data?.items ?? []} loading={list.isPending} selected={selected} onSelect={onSelect} />
      {(list.data?.total ?? 0) > SIZE ? (
        <Pagination size="small" simple current={filter.page} pageSize={SIZE} total={list.data?.total} onChange={(page) => setFilter({ ...filter, page })} />
      ) : null}
      {canManage ? null : <Typography.Text type="secondary">{t("只显示你接待过的会话")}</Typography.Text>}
    </div>
  );
}
