/**
 * Tests only. A blob sealed before seals named their algorithm (spec 01 §6.7) is a bare `crypto_box_seal`. The
 * vectors of that time keep those bytes as they were, and a reader now refuses them as `needs_newer_andvari`.
 * `withId01` gives such a seal the id 0x01 in front: the same seal in the form it has today.
 */
export function withId01(bare: Uint8Array): Uint8Array {
  const out = new Uint8Array(bare.length + 1);
  out[0] = 0x01;
  out.set(bare, 1);
  return out;
}

/**
 * What a reader answers for a vector's bare bytes: `needs_newer_andvari`, unless the bare seal happens to start with
 * 0x01; then it is read as that id, the rest of it is no seal, and it does not open (`unopenable`).
 */
export function bareVerdict(bare: Uint8Array, unopenable = "unopenable"): string {
  return bare.length > 0 && bare[0] === 0x01 ? unopenable : "needs_newer_andvari";
}
