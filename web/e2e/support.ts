import AxeBuilder from '@axe-core/playwright';
import { test as base, expect, type Page } from '@playwright/test';
import { createHmac } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { simpleParser } from 'mailparser';
import { SMTPServer } from 'smtp-server';

/** Receives every email and, in the local profile, every text message. */
class Inbox {
  private messages: { to: string; text: string }[] = [];
  private server = new SMTPServer({
    authOptional: true, disabledCommands: ['STARTTLS', 'AUTH'],
    onData: (stream, session, done) => {
      void simpleParser(stream).then((mail) => {
        for (const r of session.envelope.rcptTo) this.messages.push({ to: r.address, text: mail.text ?? '' });
        done();
      });
    },
  });
  start = () => new Promise<void>((resolve) => this.server.listen(1025, () => resolve()));
  stop = () => new Promise<void>((resolve) => this.server.close(() => resolve()));

  async next(to: string, pattern: RegExp): Promise<string> {
    let found: string | undefined;
    await expect.poll(() => {
      const at = this.messages.findIndex((m) => m.to === to && pattern.test(m.text));
      if (at >= 0) found = this.messages.splice(at, 1)[0]?.text.match(pattern)?.[0];
      return found;
    }, { message: `a message to ${to}`, timeout: 15_000 }).toBeTruthy();
    return found!;
  }
  code = (phone: string) => this.next(`91${phone}@sms.local`, /\b\d{6}\b/);
  link = async (email: string) => (await this.next(email, /https?:\/\/\S+/)).replace(/[.,:]$/, '');
}

export const test = base.extend<object, { inbox: Inbox }>({
  inbox: [async ({}, use) => { const inbox = new Inbox(); await inbox.start(); await use(inbox); await inbox.stop(); }, { scope: 'worker' }],
});
export { expect };

let count = Date.now() % 80_000_000;
export const newPhone = () => `91${String(++count).padStart(8, '0')}`;
export const newEmail = (who: string) => `${who}${++count}@example.com`;
export const newName = (what: string) => `${what} ${(++count).toString(36)}`;

/** An authenticator app. */
export function totp(secret: string, at = Date.now()): string {
  const bits = [...secret].map((c) => 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567'.indexOf(c).toString(2).padStart(5, '0')).join('');
  const key = Buffer.from(bits.match(/.{8}/g)!.map((b) => parseInt(b, 2)));
  const step = Buffer.alloc(8);
  step.writeBigUInt64BE(BigInt(Math.floor(at / 30_000)));
  const h = createHmac('sha1', key).update(step).digest();
  return String((h.readUInt32BE(h[19]! & 15) & 0x7fffffff) % 1_000_000).padStart(6, '0');
}

export async function signInByCode(page: Page, inbox: Inbox, phone: string) {
  await page.getByLabel('Mobile number').fill(phone);
  await page.getByRole('button', { name: 'Send code' }).click();
  await page.getByLabel('Code', { exact: true }).fill(await inbox.code(phone));
  await page.getByRole('button', { name: 'Continue' }).click();
}

/** Creates a Super Admin the way an operator does, then goes through the real first sign-in. */
export async function superAdmin(page: Page, inbox: Inbox) {
  const email = newEmail('admin');
  execFileSync('sh', ['../tools/create-platform-admin.sh', email, 'Platform Admin'], { env: { ...process.env, OWNER_PASSWORD: 'owner' } });
  await page.goto('/forgot-password');
  await page.getByLabel('Email').fill(email);
  await page.getByRole('button', { name: 'Send me a link' }).click();
  await page.goto(await inbox.link(email));
  await page.getByLabel('New password').fill('keeper of the platform');
  await page.getByLabel('Type it again').fill('keeper of the platform');
  await page.getByRole('button', { name: 'Save password' }).click();
  await expect(page.getByText('Your password is changed')).toBeVisible();
  await page.goto('/super-admin/login');
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Password').fill('keeper of the platform');
  await page.getByRole('button', { name: 'Sign in' }).click();
  const secret = await page.getByText(/^[A-Z2-7]{32}$/).innerText();
  await page.getByLabel('6-digit code').fill(totp(secret));
  await page.getByRole('button', { name: 'Turn on' }).click();
  await page.getByRole('button', { name: 'I have saved them' }).click();
  await expect(page.getByRole('heading', { name: 'Platform overview' })).toBeVisible();
}

export async function fillRegistration(page: Page, name: string, email: string) {
  await page.getByLabel('Restaurant name').fill(name);
  await page.getByLabel('Cuisines').fill('Tandoor, South Indian');
  await page.getByLabel('Street address').fill('1 MG Road');
  await page.getByLabel('City').fill('Bengaluru');
  await page.getByLabel('State', { exact: true }).selectOption('29');
  await page.getByLabel('PIN code').fill('560001');
  await page.getByLabel('Full name').fill('Asha Rao');
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Plan', { exact: true }).selectOption('PRO');
}

/** Automatic accessibility check, and no sideways scrolling. */
export async function wellMade(page: Page) {
  if (process.env.SHOTS) await page.screenshot({ path: `${process.env.SHOTS}/${Date.now()}-${page.viewportSize()?.width}.png` });
  const { violations } = await new AxeBuilder({ page }).analyze();
  expect(violations.map((v) => `${v.id}: ${v.nodes.map((n) => n.target).join(', ')}`)).toEqual([]);
  expect(await page.evaluate(() => Math.max(document.documentElement.scrollWidth - window.innerWidth, ...[...document.querySelectorAll('dialog[open]')].map((d) => d.scrollWidth - d.clientWidth)))).toBeLessThanOrEqual(0);
}
