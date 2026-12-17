import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';
import { readdirSync, readFileSync } from 'node:fs';
import postcss from 'postcss';
import { oldBrowserColors, themeVars, type ThemeVars } from './src/oldbrowser/oldBrowserColors';

// the theme's colours, read once from the stylesheets that set them
let theme: ThemeVars | null = null;
const readTheme = () =>
  (theme ??= themeVars(readdirSync('src/styles').filter((f) => f.endsWith('.css')).map((f) => postcss.parse(readFileSync('src/styles/' + f, 'utf8')))));

export default defineConfig({
  plugins: [react()],
  // the VM's users browse with Edge 105 (ADR-131, ADR-136)
  css: { postcss: { plugins: [oldBrowserColors(readTheme)] } },
  // MapLibre 6 computes its worker URL at run time; pre-bundling would break it (ADR-032)
  optimizeDeps: { exclude: ['maplibre-gl'] },
  build: {
    outDir: 'dist',
    target: ['chrome105', 'edge105', 'firefox104', 'safari16'],
    sourcemap: false,
    assetsInlineLimit: 0,
    rollupOptions: { output: { manualChunks: { react: ['react', 'react-dom'], leaflet: ['leaflet'] } } },
  },
  server: {
    port: 5173,
    // MOVER_API=http://localhost:8088 runs the dev server against the test environment's web container
    proxy: {
      '/auth': {
        target: (globalThis as { process?: { env: Record<string, string | undefined> } }).process?.env.MOVER_API ?? 'http://localhost:8080',
        changeOrigin: false,
      },
      '/api': {
        target: (globalThis as { process?: { env: Record<string, string | undefined> } }).process?.env.MOVER_API ?? 'http://localhost:8080',
        changeOrigin: false,
      },
    },
  },
  test: { environment: 'node', include: ['src/**/*.test.ts'] },
});
