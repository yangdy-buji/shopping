/** 顶部搜索框：普通 GET 表单提交到 /search（无需客户端脚本）。 */
export function SearchBox({ defaultValue }: { defaultValue?: string }) {
  return (
    <form role="search" method="get" action="/search" className="flex w-full max-w-xl">
      <label htmlFor="site-search" className="sr-only">
        Search products
      </label>
      <input
        id="site-search"
        name="q"
        type="search"
        defaultValue={defaultValue}
        maxLength={128}
        placeholder="Search products"
        className="w-full rounded-l-control border border-line px-3 py-2"
      />
      <button type="submit" className="rounded-r-control bg-brand-600 px-4 font-medium text-white hover:bg-brand-700">
        Search
      </button>
    </form>
  );
}
