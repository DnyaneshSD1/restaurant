import { defineConfig, devices } from '@playwright/test';

// The real website and API together. PostgreSQL and Redis must be running and migrated or empty;
// the API jar must be built. See DEVELOPMENT.md.
const origin = 'http://localhost:8000';
const secrets = { OWNER_PASSWORD: 'owner', APP_PASSWORD: 'app', RELAY_PASSWORD: 'relay', ADMIN_PASSWORD: 'admin', JWT_SECRET: 'e2e-only-signing-key-0123456789abcdef', DATA_KEY: 'e2e-only-data-key-0123456789abcdefgh' };

export default defineConfig({
  testDir: 'e2e',
  workers: 1, // one inbox, shared
  retries: process.env.CI ? 1 : 0,
  reporter: process.env.CI ? [['list'], ['html', { open: 'never' }]] : 'list',
  use: {
    baseURL: origin, trace: 'retain-on-failure', locale: 'en-IN',
    launchOptions: process.env.CHROME_PATH ? { executablePath: process.env.CHROME_PATH, args: ['--no-sandbox'] } : {},
  },
  projects: [
    { name: 'desktop', use: { ...devices['Desktop Chrome'] } },
    { name: 'phone', use: { ...devices['Pixel 7'] } },
  ],
  webServer: [
    { command: 'java -jar ../backend/target/platform-api.jar', url: 'http://localhost:8080/actuator/health', timeout: 120_000, reuseExistingServer: !process.env.CI,
      env: { ...secrets, SPRING_PROFILES_ACTIVE: 'local', PLATFORM_RELAY_ENABLED: 'false', PUBLIC_ORIGIN: origin, SMTP_PORT: '1025' } },
    { command: 'npm start', url: 'http://localhost:3000/robots.txt', env: { PUBLIC_ORIGIN: origin }, reuseExistingServer: !process.env.CI },
    { command: 'node e2e/gateway.mjs', url: `${origin}/robots.txt`, reuseExistingServer: !process.env.CI },
  ],
});
