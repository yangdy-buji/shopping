import type { ReactNode } from "react";
import { MiniProgramContentOnly } from "@/components/legal/mini-program-content-only";

export default function Layout({ children }: { children: ReactNode }) {
  return <MiniProgramContentOnly>{children}</MiniProgramContentOnly>;
}
