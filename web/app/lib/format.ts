const rupees = new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR' });

/** Money arrives as whole paise. 29400 -> ₹294.00, 12500000 -> ₹1,25,000.00 */
export function formatMoney(paise: number): string {
  if (!Number.isSafeInteger(paise)) throw new RangeError('Money must be whole paise');
  return rupees.format(paise / 100);
}

/** Minutes since an order was placed, for kitchen tickets. */
export function minutesSince(iso: string, now: Date): number {
  return Math.max(0, Math.floor((now.getTime() - new Date(iso).getTime()) / 60_000));
}

export function formatTime(iso: string, timeZone = 'Asia/Kolkata'): string {
  return new Intl.DateTimeFormat('en-IN', { hour: 'numeric', minute: '2-digit', timeZone }).format(new Date(iso));
}

export const when = (iso: string) => new Intl.DateTimeFormat('en-IN', { dateStyle: 'medium', timeStyle: 'short', timeZone: 'Asia/Kolkata' }).format(new Date(iso));

/** People type rupees. Works on the text, because 1.1 * 100 is not 110 to a computer. */
export function toPaise(rupees: string): number | null {
  const m = /^(\d{1,7})(?:\.(\d{1,2}))?$/.exec(rupees.replace(/[₹,\s]/g, ''));
  return m ? Number(m[1]) * 100 + Number((m[2] ?? '').padEnd(2, '0')) : null;
}
export const toRupees = (paise: number) => (paise % 100 === 0 ? String(paise / 100) : (paise / 100).toFixed(2));
