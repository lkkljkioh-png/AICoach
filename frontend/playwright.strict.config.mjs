import { defineConfig } from '@playwright/test';
import qa from './playwright.qa.config.mjs';

export default defineConfig(qa, {
    use: { extraHTTPHeaders: { Origin: 'http://localhost:5173' } }
});
