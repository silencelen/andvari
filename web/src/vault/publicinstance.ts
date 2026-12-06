import { isHex64, isUuid } from "../crypto/trust/grammar";

/**
 * The public instance's baked constants (design §0.3, §4.4), byte-equal to `spec/public-instance.json`
 * (pinned by pinstore.test.ts). A value that starts with `PLACEHOLDER:` does not exist: while one does,
 * there is no baked root, and the public origin is pinned like any other (behind the Trust Gate).
 */
export const PUBLIC_INSTANCE_SOURCE = {
  origin: "https://vault.andvaripass.com",
  instanceId: "a5110b95-3bdb-4d81-aea5-91b9a59a1047",
  card0Hash: "6912638b94e1b26ba04d8568adcf1f41d47ed4daf60fbaf26fc9e4688e1f3e9f",
  kind: "public",
  name: "andvari",
} as const;

export interface BakedInstance {
  readonly origin: string;
  readonly instanceId: string;
  readonly card0Hash: string;
  readonly kind: "public" | "private";
}

/** The baked root, or null while any of its values is still a placeholder. */
export function bakedInstance(): BakedInstance | null {
  const s = PUBLIC_INSTANCE_SOURCE as { origin: string; instanceId: string; card0Hash: string; kind: string };
  if (!isUuid(s.instanceId) || !isHex64(s.card0Hash) || (s.kind !== "public" && s.kind !== "private")) return null;
  return { origin: s.origin, instanceId: s.instanceId, card0Hash: s.card0Hash, kind: s.kind };
}
