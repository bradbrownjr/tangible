import adapter from '@sveltejs/adapter-static';
import { sveltekit } from '@sveltejs/kit/vite';
import { vitePreprocess } from '@sveltejs/vite-plugin-svelte';
import { defineConfig } from 'vite';

export default defineConfig({
    plugins: [
        sveltekit({
            preprocess: vitePreprocess(),
            // Static SPA: served from FastAPI as a fallback. All routes resolve
            // through index.html and call the API at the same origin.
            adapter: adapter({
                pages: 'build',
                assets: 'build',
                fallback: 'index.html',
                strict: false
            })
        })
    ],
    server: {
        port: 5173,
        proxy: {
            // Forward API calls to the local FastAPI server during dev so the
            // browser sees a single origin (no CORS, no cookie weirdness).
            '/auth':       { target: 'http://localhost:8080', changeOrigin: true },
            '/collections':{ target: 'http://localhost:8080', changeOrigin: true },
            '/items':      { target: 'http://localhost:8080', changeOrigin: true },
            '/tags':       { target: 'http://localhost:8080', changeOrigin: true },
            '/contacts':   { target: 'http://localhost:8080', changeOrigin: true },
            '/loans':      { target: 'http://localhost:8080', changeOrigin: true },
            '/imports':    { target: 'http://localhost:8080', changeOrigin: true },
            '/healthz':    { target: 'http://localhost:8080', changeOrigin: true },
            '/version':    { target: 'http://localhost:8080', changeOrigin: true },
            '/config':     { target: 'http://localhost:8080', changeOrigin: true }
        }
    }
});
