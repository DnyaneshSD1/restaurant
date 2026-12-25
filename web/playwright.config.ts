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
      // Live updates go through Kafka, so a broker must be running: CI starts one, DEVELOPMENT.md says how locally.
      // Every journey creates its Super Admin through a password reset, all from this one address; with retries that
      // passes the production limit of 20 an hour, so the test server allows more.
      env: { ...secrets, SPRING_PROFILES_ACTIVE: 'local', KAFKA_SERVERS: process.env.KAFKA_SERVERS ?? 'localhost:9092', PUBLIC_ORIGIN: origin, SMTP_PORT: '1025',
        PLATFORM_SECURITY_RESETS_PER_ADDRESS_HOUR: '500' } },
    { command: 'npm start', url: 'http://localhost:3000/robots.txt', env: { PUBLIC_ORIGIN: origin }, reuseExistingServer: !process.env.CI },
    { command: 'node e2e/gateway.mjs', url: `${origin}/robots.txt`, reuseExistingServer: !process.env.CI },
  ],
});
