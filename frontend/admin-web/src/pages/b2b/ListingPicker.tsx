import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { Select } from "antd";
import { useState } from "react";
import { t } from "../../i18n";
import { b2bApi, type B2bListing } from "./b2bApi";

/** 按编号、标题搜展示商品（须有 b2b:listing，没有的不要渲染它）。 */
export function ListingPicker({ label, publishedOnly, onPick }: { label: string; publishedOnly?: boolean; onPick: (l: B2bListing) => void }) {
  const [keyword, setKeyword] = useState("");
  const q = useQuery({ meta: { silentError: true },
    queryKey: ["b2b-listing-pick", keyword, !!publishedOnly],
    queryFn: () => b2bApi.listings({ keyword, status: publishedOnly ? "PUBLISHED" : undefined, page: 1, size: 20 }),
    placeholderData: keepPreviousData,
  });
  const items = q.data?.items ?? [];
  return (
    <Select
      showSearch
      value={null}
      style={{ width: 320 }}
      aria-label={label}
      placeholder={label}
      filterOption={false}
      onSearch={setKeyword}
      loading={q.isFetching}
      notFoundContent={q.isError ? t("加载失败") : q.isPending ? t("加载中") : t("没有匹配的展示商品")}
      options={items.map((l) => ({ value: l.id!, label: `${l.refNo ?? ""} ${l.content?.title?.zh || l.content?.title?.en || ""}`.trim() }))}
      onChange={(id: string | null) => {
        const hit = items.find((l) => l.id === id);
        if (hit) onPick(hit);
        setKeyword("");
      }}
    />
  );
}
