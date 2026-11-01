import { EmptyState } from "@/components/ui/states";

/** 已封禁（召回或违规）的商品：HTTP 410，不展示商品信息。 */
export function ProductUnavailable() {
  return (
    <section aria-labelledby="gone-title" className="space-y-4">
      <h1 id="gone-title" className="text-2xl font-semibold">
        This item is no longer available
      </h1>
      <EmptyState
        title="We've removed this listing"
        description="It can't be purchased on Yuanyuan anymore."
        action={{ label: "Continue shopping", href: "/" }}
      />
    </section>
  );
}
