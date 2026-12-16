import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
// @ts-expect-error type error without @types/node package
import process from "node:process";
import tailwindcss from "@tailwindcss/vite";

const host = process.env.TAURI_DEV_HOST;

export default defineConfig(() => ({
    plugins: [react(), tailwindcss()],

    clearScreen: false,

    server: {
        port: 1420,
        strictPort: true,
        host: host || false,

        proxy: {
            "/api": {
                target: "http://127.0.0.1:8081",
                changeOrigin: true,
            },
        },

        hmr: host
            ? {
                protocol: "ws",
                host,
                port: 1421,
            }
            : undefined,

        watch: {
            ignored: ["**/src-tauri/**"],
        },
    },
}));
