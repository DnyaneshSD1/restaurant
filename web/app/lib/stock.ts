/** Units a quantity may be typed in, by the ingredient's base unit. The server converts and checks again. */
export const unitsFor: Record<string, { code: string; label: string }[]> = {
  g: [{ code: 'g', label: 'g' }, { code: 'kg', label: 'kg' }],
  ml: [{ code: 'ml', label: 'ml' }, { code: 'l', label: 'litres' }],
  pc: [{ code: 'pc', label: 'pieces' }, { code: 'dozen', label: 'dozen' }],
};
export const baseWords: Record<string, string> = { g: 'grams', ml: 'millilitres', pc: 'pieces' };

/** How much there is, the way a cook would say it: 1.25 kg rather than 1250 g. */
export function amount(quantity: number, base: string): string {
  const n = (x: number) => new Intl.NumberFormat('en-IN', { maximumFractionDigits: 3 }).format(x);
  if (base !== 'pc' && Math.abs(quantity) >= 1000) return `${n(quantity / 1000)} ${base === 'g' ? 'kg' : 'l'}`;
  return `${n(quantity)} ${base === 'pc' ? (Math.abs(quantity) === 1 ? 'piece' : 'pieces') : base}`;
}

/** A number typed by a person, with up to three decimals; null if it is not one. */
export function toQuantity(text: string): number | null {
  const t = text.replace(/,/g, '').trim();
  return /^-?\d{1,9}(\.\d{1,3})?$/.test(t) ? Number(t) : null;
}

export const movementWords: Record<string, string> = {
  RECEIPT: 'Received', CONSUME: 'Used by an order', REVERSE: 'Returned from a cancelled order', WASTE: 'Wasted', ADJUST: 'Count corrected', TRANSFER_IN: 'Arrived from a branch', TRANSFER_OUT: 'Sent to a branch',
};
