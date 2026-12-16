import { defineConfig } from '@playwright/test';

export default defineConfig({
    testDir: './tests',
    timeout: 15000,
    testMatch: 'rankings.spec.js',
    outputDir: './test-results/rankings',
    use: { baseURL: 'http://localhost:5397' },
    webServer: { command: 'npm run dev -- --port 5397 --strictPort', url: 'http://localhost:5397' },
});
