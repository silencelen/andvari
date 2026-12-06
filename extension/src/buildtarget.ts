/**
 * Which browser build this bundle is. build.mjs defines __ANDVARI_TARGET__ ("chrome" | "firefox" |
 * "safari") through esbuild; anything that loads the source unbundled (node --test, tsc) sees it
 * undefined and gets "chrome", the historical default.
 *
 * LEAF module: no chrome import, so the node test runner can load it directly.
 */
declare const __ANDVARI_TARGET__: string | undefined;

export type BuildTarget = "chrome" | "firefox" | "safari";

export const BUILD_TARGET: BuildTarget =
  typeof __ANDVARI_TARGET__ === "string" && (__ANDVARI_TARGET__ === "firefox" || __ANDVARI_TARGET__ === "safari")
    ? __ANDVARI_TARGET__
    : "chrome";

declare const __ANDVARI_CHROME_STORE__: boolean | undefined;

/** The Chrome Web Store build of the Chrome target (build.mjs CHROMESTORE): the package uploaded to the store, as
 *  against the zip that is unpacked and loaded by hand. Unbundled source, and every other build, is not it. */
export const CHROME_STORE_BUILD: boolean =
  BUILD_TARGET === "chrome" && typeof __ANDVARI_CHROME_STORE__ === "boolean" && __ANDVARI_CHROME_STORE__;

/** The Safari build ships inside the iOS app and updates through the App Store, and the Chrome Web Store updates the
 *  build it installed, so neither may poll our /downloads channel or offer a download link. The sideloaded Chrome zip
 *  and the Firefox add-on (its own update_url, and the banner beside it) keep the channel. */
export function selfUpdateChannelAllowed(target: BuildTarget = BUILD_TARGET, chromeStore: boolean = CHROME_STORE_BUILD): boolean {
  return target !== "safari" && !(target === "chrome" && chromeStore);
}

/** On iOS the system's AutoFill fills logins (the andvari app's credential provider), so the Safari build never puts
 *  its own fill menu on a login field. Save capture and the popup are unaffected. */
export function loginFillOverlayAllowed(target: BuildTarget = BUILD_TARGET): boolean {
  return target !== "safari";
}
