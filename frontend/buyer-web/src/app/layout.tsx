import type { Metadata } from "next";
import Link from "next/link";
import { SkipLink } from "@/components/ui/skip-link";
import "./globals.css";

export const metadata: Metadata = {
  title: { default: "Yuanyuan", template: "%s | Yuanyuan" },
  description: "Shop quality products with fast shipping and easy returns.",
};

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="en">
      <body className="min-h-screen antialiased">
        <SkipLink />
        <header className="border-b border-line">
          <div className="mx-auto flex max-w-6xl items-center justify-between px-4 py-3">
            <Link href="/" className="text-lg font-semibold text-ink">
              Yuanyuan
            </Link>
            <nav aria-label="Account">
              <a href="/account" className="text-sm text-ink-muted hover:text-ink">
                Sign in
              </a>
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
