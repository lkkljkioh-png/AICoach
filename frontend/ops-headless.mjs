import config from './playwright.config.js'
export default { ...config, use: { ...config.use, headless: true, trace: 'off', video: 'off', screenshot: 'off' } }
