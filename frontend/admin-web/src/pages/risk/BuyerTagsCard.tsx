import { useQuery, useQueryClient } from "@tanstack/react-query";
import { errorMessage, request } from "@yuanyuan/api-client";
import { App, Popconfirm, Select, Space, Tag, Typography } from "antd";
import { useState } from "react";
import { t as tr } from "../../i18n";
import { formatSiteTime } from "../../siteTime";
import { Button } from "../../ui/async";
import { base, post, type EntityTag, type TagDefinition } from "../product/tagsShared";

/**
 * 买家详情里的会员标（变更 iteration-5 #1056）：带测试标（plat.test）的账号能看、能买测试商品。
 * 查看与打标都需 ext:tag；带值的标或要设到期时间的，到“标签与扩展属性”页的实例页签打。
 */
export function BuyerTagsCard({ userId }: { userId: string }) {
  const { message } = App.useApp();
  const qc = useQueryClient();
  const [code, setCode] = useState<string>();
  const path = `/entities/USER/${encodeURIComponent(userId)}`;
  const key = ["buyer-tags", userId];
  const tags = useQuery({ meta: { silentError: true }, queryKey: key, queryFn: () => request<EntityTag[]>(`${base}${path}`) });
  const defs = useQuery({
    meta: { silentError: true },
    queryKey: ["tag-definitions"],
    queryFn: () => request<TagDefinition[]>(`${base}/definitions`),
  });
  const run = async (work: () => Promise<EntityTag[]>) => {
    try {
      qc.setQueryData(key, await work());
      setCode(undefined);
      message.success(tr("已保存"));
    } catch (e) {
      message.error(errorMessage(e, tr("操作失败")));
    }
  };
  const owned = new Set((tags.data ?? []).map((t) => t.code));
  const choices = (defs.data ?? []).filter(
    (d) =>
      d.status === "ACTIVE" &&
      d.valueType === "BOOL" &&
      (d.targets ?? []).includes("USER") &&
      (d.writableBy ?? []).includes("OPS") &&
      !owned.has(d.code),
  );
  return (
    <div>
      <Typography.Title level={5}>{tr("会员标")}</Typography.Title>
      {tags.isError && <Typography.Text type="danger">{errorMessage(tags.error, tr("加载失败"))}</Typography.Text>}
      <Space direction="vertical">
        {tags.data?.length === 0 && <Typography.Text type="secondary">{tr("还没有会员标")}</Typography.Text>}
        {(tags.data ?? []).map((t) => (
          <Space key={t.code}>
            <Tag color="purple">{t.value && t.value !== "true" ? `${t.code} = ${t.value}` : t.code}</Tag>
            {t.expireAt && <Typography.Text type="secondary">{tr("到期 {{time}}", { time: formatSiteTime(t.expireAt) })}</Typography.Text>}
            <Popconfirm
              title={tr("撤掉这个会员标？")}
              onConfirm={() => run(() => request<EntityTag[]>(`${base}${path}/${encodeURIComponent(t.code!)}`, { method: "DELETE" }))}
            >
              <Button size="small" type="link" danger>
                {tr("撤标")}</Button>
            </Popconfirm>
          </Space>
        ))}
        <Space>
          <Select
            aria-label={tr("会员标")}
            style={{ width: 240 }}
            placeholder={tr("选择会员标")}
            value={code}
            onChange={setCode}
            options={choices.map((d) => ({ value: d.code!, label: d.code! }))}
          />
          <Button disabled={!code} onClick={() => run(() => post<EntityTag[]>(path, { code }))}>{tr("打标")}</Button>
        </Space>
      </Space>
    </div>
  );
}
