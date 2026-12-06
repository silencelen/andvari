import { choosable, rowLines, type SaveVaultRow } from "./savevault";

/**
 * The vault rows of the toolbar popup's switch and of the options page's default (savevault.ts): one radio per row, the
 * personal row first, every shared row with its "Shared vault ·" line; a greyed row is listed with its reason and
 * cannot be chosen. Text only (textContent), never markup.
 */
export function renderVaultRows(list: HTMLElement, rows: readonly SaveVaultRow[], selected: string | null, onPick: (vaultId: string) => void): void {
  const made = rows.map((r) => {
    const lines = rowLines(r);
    const b = document.createElement("button");
    b.type = "button";
    b.className = choosable(r.reason) ? "vault-row" : "vault-row greyed";
    b.setAttribute("role", "radio");
    b.setAttribute("aria-checked", String(r.vaultId === selected));
    b.dataset.vaultId = r.vaultId;
    const first = document.createElement("span");
    first.className = "vault-row-name";
    first.textContent = lines.first;
    b.appendChild(first);
    if (lines.second !== null) {
      const second = document.createElement("span");
      second.className = "vault-row-line muted";
      second.textContent = lines.second;
      b.appendChild(second);
    }
    if (!choosable(r.reason)) {
      b.disabled = true;
      b.setAttribute("aria-disabled", "true");
    } else {
      b.addEventListener("click", () => {
        if (r.vaultId !== selected) onPick(r.vaultId);
      });
    }
    return b;
  });
  list.replaceChildren(...made);
}
