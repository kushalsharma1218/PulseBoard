import { defineConfig } from 'vitest/config';
import react from '@vitejs/plugin-react';

// The build lands in META-INF/resources, which Spring Boot serves as static content from the jar.
export default defineConfig({
  plugins: [react()],
  build: {
    outDir: 'target/classes/META-INF/resources',
    emptyOutDir: true,
    assetsInlineLimit: 0,
  },
  server: {
    // `npm run dev` talks to a control-plane running on 8080
    proxy: {
      '/api': 'http://localhost:8080',
      '/graphql': 'http://localhost:8080',
      // page loads of /status/{slug} stay on the dev server; data and the live stream go to the backend
      '/status': {
        target: 'http://localhost:8080',
        bypass: (req) => (req.headers.accept?.includes('text/html') ? '/index.html' : undefined),
      },
      '/config.json': 'http://localhost:8080',
    },
  },
  test: {
    environment: 'jsdom',
  },
});
