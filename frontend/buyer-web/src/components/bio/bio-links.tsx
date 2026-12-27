import { useTranslations } from "next-intl";
import { liveEntries, type BioPageData } from "@/lib/bio";
import { SizedImage } from "@/components/ui/sized-image";

/** link-in-bio 条目列表（大按钮，手机优先）：每条是追踪短链，整行可点。 */
export function BioLinks({ page }: { page: BioPageData | null }) {
  const t = useTranslations("page.bio");
  const entries = liveEntries(page);
  const name = page?.displayName ?? (page?.handle ? `@${page.handle}` : null);
  return (
    <div className="mx-auto max-w-md space-y-6 px-4 py-6">
      <header className="space-y-1 text-center">
        <h1 className="text-2xl font-semibold">{name ?? t("title")}</h1>
        <p className="text-ink-muted">{t("subtitle")}</p>
      </header>
      {entries.length === 0 ? (
        <p className="text-center text-ink-muted" role="status">
          {t("empty")}
        </p>
      ) : (
        <ul className="space-y-3">
          {entries.map((e) => (
            <li key={e.entryId}>
              <a
                className="flex min-h-14 items-center gap-3 vs-card p-3 font-medium shadow-sm hover:border-brand-600"
                href={e.url}
                rel="noopener"
              >
                {e.imageUrl && <SizedImage use="thumb" src={e.imageUrl} alt="" width={48} height={48} className="h-12 w-12 shrink-0 rounded object-cover" />}
                <span className="flex-1">{e.title}</span>
              </a>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
