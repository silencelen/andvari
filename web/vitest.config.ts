import { fileURLToPath } from "node:url";
import { defineConfig } from "vitest/config";

export default defineConfig({
  resolve: {
    alias: {
      // libsodium-wrappers-sumo 0.7.16 shipped an ESM entry that imported
      // ./libsodium-sumo.mjs — a file excluded from the npm package — so the CJS
      // build (which resolves the libsodium-sumo dependency normally) is used, and
      // 0.8.4 keeps it. The exports map blocks subpath imports, hence the absolute path.
      "libsodium-wrappers-sumo": fileURLToPath(
        new URL("./node_modules/libsodium-wrappers-sumo/dist/modules-sumo/libsodium-wrappers.js", import.meta.url),
      ),
    },
  },
  test: {
    environment: "node",
  },
});
