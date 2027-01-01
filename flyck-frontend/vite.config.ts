import fs from "node:fs";
import path from "node:path";
import react, { reactCompilerPreset } from "@vitejs/plugin-react";
import babel from "@rolldown/plugin-babel";
import tailwindcss from "@tailwindcss/vite";
import { defineConfig, type Plugin } from "vite";

function media404GuardPlugin(): Plugin {
  const middleware = (
    req: { url?: string },
    res: { statusCode: number; setHeader: (k: string, v: string) => void; end: (b: string) => void },
    next: () => void,
    rootDir: string,
  ) => {
    const rawUrl = (req.url || "").split("?")[0];
    if (rawUrl.startsWith("/images/products/")) {
      const rel = rawUrl.replace(/^\/+/, "");
      if (rel.includes("..")) {
        res.statusCode = 400;
        res.setHeader("Content-Type", "text/plain; charset=utf-8");
        res.end("Bad path");
        return;
      }
      const abs = path.resolve(rootDir, rel);
      if (!fs.existsSync(abs) || !fs.statSync(abs).isFile()) {
        res.statusCode = 404;
        res.setHeader("Content-Type", "text/plain; charset=utf-8");
        res.end("Product image not found");
        return;
      }
    }
    next();
  };

  return {
    name: "flyck-media-404-guard",
    configureServer(server) {
      const publicDir = server.config.publicDir;
      server.middlewares.use((req, res, next) => middleware(req, res, next, publicDir));
    },
    configurePreviewServer(server) {
      const outDir = path.resolve(server.config.root, server.config.build.outDir);
      server.middlewares.use((req, res, next) => middleware(req, res, next, outDir));
    },
  };
}

export default defineConfig({
  plugins: [
    media404GuardPlugin(),
    react(),
    babel({ presets: [reactCompilerPreset()] }),
    tailwindcss(),
  ],
  server: {
    allowedHosts: [".vercel.run", ".v0.build"],
  },
  build: {
    rolldownOptions: {
      output: {
        // Keep large vendors in their own long-lived chunks instead of the entry bundle.
        // Each group is only emitted when its modules are actually reachable.
        codeSplitting: {
          groups: [
            {
              name: "react-vendor",
              test: /node_modules[\\/](react|react-dom|scheduler)[\\/]/,
              priority: 30,
            },
            {
              name: "motion-vendor",
              test: /node_modules[\\/](motion|framer-motion|motion-dom|motion-utils)[\\/]/,
              priority: 20,
            },
            {
              name: "leaflet-vendor",
              test: /node_modules[\\/](leaflet|react-leaflet|@react-leaflet)[\\/]/,
              priority: 10,
            },
          ],
        },
      },
    },
  },
});
