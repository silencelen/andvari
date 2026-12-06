// The passkey page script (passkeyhook.ts): built and registered only when the build's passkey switch is on
// (passkeyflag.ts). A content script: it exports nothing.
import { installPasskeyPage, type PageGlobals } from "./passkeyhook.ts";

installPasskeyPage(globalThis as unknown as PageGlobals);
