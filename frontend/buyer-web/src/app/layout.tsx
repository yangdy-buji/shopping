import type { Metadata } from "next";
import Link from "next/link";
import { AccountNav } from "@/components/account/account-nav";
import { SearchBox } from "@/components/catalog/search-box";
import { SkipLink } from "@/components/ui/skip-link";
import "./globals.css";

export const metadata: Metadata = {
  // canonical 等相对地址的基准（买家站主域；本地为网关地址）
  metadataBase: new URL(process.env.SITE_URL ?? "http://localhost:8000"),
  title: { default: "Yuanyuan", template: "%s | Yuanyuan" },
  description: "Shop quality products with fast shipping and easy returns.",
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="en">
      <body className="min-h-screen antialiased">
        <SkipLink />
        <header className="border-b border-line">
          <div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-3 px-4 py-3">
            <Link href="/" className="text-lg font-semibold text-ink">
              Yuanyuan
            </Link>
            <Link href="/c" className="text-ink hover:underline">
              Categories
            </Link>
            <SearchBox />
            <nav aria-label="Account">
              <AccountNav />
            </nav>
          </div>
        </header>
        <main id="main" className="mx-auto max-w-6xl px-4 py-8">
          {children}
        </main>
      </body>
    </html>
  );
}
