/** 公司网站：后端只收 http / https，这里再核一次，别的协议按文字显示。新窗口打开，不带来源。 */
export function WebsiteLink({ url }: { url?: string | null }) {
  if (!url) return <>—</>;
  if (!/^https?:\/\//i.test(url)) return <span>{url}</span>;
  return (
    <a href={url} target="_blank" rel="noopener noreferrer nofollow" style={{ overflowWrap: "anywhere" }}>
      {url}
    </a>
  );
}
