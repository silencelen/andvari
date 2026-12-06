// The passkey relay (passkeyport.ts): built and registered only when the build's passkey switch is on
// (passkeyflag.ts). A content script: it exports nothing.
import { installPasskeyRelay } from "./passkeyport.ts";

installPasskeyRelay(window, (m) => chrome.runtime.sendMessage({ type: "passkeyRequest", kind: m.kind }));
