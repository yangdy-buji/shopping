import type { ComponentType } from "react";
import type { LegalIdentity } from "@/lib/site";
import { StaticAccessibility } from "./static/accessibility";
import { StaticIntellectualProperty } from "./static/intellectual-property";
import { StaticNoticeAtCollection } from "./static/notice-at-collection";
import { StaticPrivacy } from "./static/privacy";
import { StaticReturns } from "./static/returns";
import { StaticShipping } from "./static/shipping";
import { StaticTerms } from "./static/terms";

/** 迁移脚本生成器与对比测试共用的 slug → 静态页（只给测试用）。 */
export const STATIC_POLICIES: Record<string, ComponentType<{ legal: LegalIdentity }>> = {
  returns: StaticReturns,
  shipping: StaticShipping,
  privacy: StaticPrivacy,
  "notice-at-collection": StaticNoticeAtCollection,
  terms: StaticTerms,
  accessibility: StaticAccessibility,
  "intellectual-property": StaticIntellectualProperty,
};

export const POLICY_SEED_ORDER = ["returns", "shipping", "privacy", "notice-at-collection", "terms", "accessibility", "intellectual-property"] as const;
