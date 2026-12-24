import { defineConfig } from 'vite';
import type { Plugin } from 'vite';
import react from '@vitejs/plugin-react';
import { buildIdOf, serviceWorkerSource, shellFiles } from './src/app/serviceWorker/shell';

/**
 * Vendor chunks by npm package. Route pages are lazy chunks (src/app/routes.tsx), so `charts` downloads only with the
 * pages that draw charts. React gets its own chunk: left to Rollup, React's internals landed in `charts`, which made
 * the entry import the charts chunk eagerly. Packages added to recharts later simply fall back to Rollup's chunking.
 */
const vendorChunks: [chunk: string, packages: RegExp][] = [
  ['react', /^(react|react-dom|scheduler)$/],
  ['motion', /^(motion|framer-motion|motion-dom|motion-utils)$/],
  [
    'charts',
    /^(recharts|victory-vendor|d3-.+|internmap|@reduxjs\/toolkit|redux|redux-thunk|reselect|immer|react-redux|use-sync-external-store|decimal\.js-light|es-toolkit|eventemitter3|tiny-invariant|clsx|@standard-schema\/.+)$/,
  ],
];
/** Package of a module id (the innermost `node_modules/<name>` or `node_modules/@scope/<name>`). */
const packageName = (id: string) =>
  /.*\/node_modules\/((?:@[^/]+\/)?[^/]+)/.exec(id.replaceAll('\\', '/'))?.[1];

type Fs = {
  readdirSync(path: string, options: { recursive: true }): string[];
  readFileSync(path: string): Uint8Array;
  writeFileSync(path: string, data: string): void;
};

/**
 * V123: writes `sw.js` into the build after everything else is written (public files included): the shell file list
 * and a build id over their contents go into the worker, so each build gets its own cache. No plugin dependency.
 */
function shellWorker(): Plugin {
  let outDir = '';
  return {
    name: 'dexlanka-shell-worker',
    apply: 'build',
    configResolved(config) {
      const dir = config.build.outDir.replaceAll('\\', '/');
      outDir = /^(\/|[A-Za-z]:\/)/.test(dir) ? dir : `${config.root}/${dir}`;
    },
    async closeBundle() {
      const fs = (await import(/* @vite-ignore */ 'node:' + 'fs')) as Fs;
      const files = shellFiles(fs.readdirSync(outDir, { recursive: true }));
      const contents = files.map((name) => ({ name, bytes: fs.readFileSync(outDir + name) }));
      fs.writeFileSync(`${outDir}/sw.js`, serviceWorkerSource(await buildIdOf(contents), files));
    },
  };
}

export default defineConfig({
  plugins: [react(), shellWorker()],
  build: {
    rollupOptions: {
      output: {
        manualChunks(id) {
          const name = packageName(id);
          return name ? vendorChunks.find(([, packages]) => packages.test(name))?.[0] : undefined;
        },
      },
    },
  },
  server: { port: 5173, proxy: { '/api': { target: 'http://127.0.0.1:8080', changeOrigin: true } } },
  preview: { port: 4173 },
});
