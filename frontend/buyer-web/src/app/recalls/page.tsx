import type { Metadata } from "next";
import { RecallList } from "@/components/recall/recall-views";

/** 召回公告列表（公开；变更 iteration-5 #72）。 */
export const metadata: Metadata = {
  title: "Product safety recalls",
  description: "Recalls of products sold on our store and how to get your remedy.",
};
export const dynamic = "force-dynamic";

export default function RecallsPage() {
  return <RecallList />;
}
