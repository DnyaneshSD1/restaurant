import type { Schemas } from './api';

type Result = { razorpay_payment_id: string; razorpay_order_id: string; razorpay_signature: string };
type CheckoutCtor = new (options: Record<string, unknown>) => { open(): void; on(event: string, handler: (r: { error?: { description?: string } }) => void): void };
declare global { interface Window { Razorpay?: CheckoutCtor } }

const SRC = 'https://checkout.razorpay.com/v1/checkout.js';

/** Razorpay's own payment window. Card and UPI details are typed there, never on our pages. */
export async function loadCheckout(): Promise<CheckoutCtor> {
  if (window.Razorpay) return window.Razorpay;
  await new Promise<void>((resolve, reject) => {
    const s = document.createElement('script');
    s.src = SRC;
    s.async = true;
    s.onload = () => resolve();
    s.onerror = () => reject(new Error('Razorpay could not be reached. Check the connection and try again.'));
    document.head.appendChild(s);
  });
  if (!window.Razorpay) throw new Error('Razorpay could not be reached. Check the connection and try again.');
  return window.Razorpay;
}

/** Opens Checkout and resolves with Razorpay's signed answer, or null when the window is closed unpaid. */
export async function pay(session: Schemas['CheckoutSession']): Promise<Schemas['CheckoutResult'] | null> {
  const Checkout = await loadCheckout();
  return new Promise((resolve, reject) => {
    const c = new Checkout({
      key: session.publicKey, order_id: session.providerOrderId, amount: session.amount, currency: 'INR', name: session.name ?? 'Subscription', description: session.description,
      prefill: session.prefill ?? {}, theme: { color: '#0f766e' },
      handler: (r: Result) => resolve({ providerOrderId: r.razorpay_order_id, providerPaymentId: r.razorpay_payment_id, signature: r.razorpay_signature }),
      modal: { ondismiss: () => resolve(null) },
    });
    c.on('payment.failed', (r) => reject(new Error(r.error?.description ? `The payment did not go through: ${r.error.description}` : 'The payment did not go through.')));
    c.open();
  });
}
