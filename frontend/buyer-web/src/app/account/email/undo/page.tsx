import type { Metadata } from "next";
import { EmailUndo } from "@/components/account/email-change";

export const metadata: Metadata = { title: "Undo email change", robots: { index: false } };

/** 原邮箱邮件中的撤销链接（/account/email/undo?token=…）：免登录，不包 RequireBuyer。 */
export default async function EmailUndoPage({ searchParams }: { searchParams: Promise<{ token?: string }> }) {
  const { token } = await searchParams;
  return <EmailUndo token={typeof token === "string" && /^[A-Za-z0-9_-]{16,128}$/.test(token) ? token : null} />;
}
