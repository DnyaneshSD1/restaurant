import { zodResolver } from '@hookform/resolvers/zod';
import { useQueryClient } from '@tanstack/react-query';
import { useEffect, useState } from 'react';
import { useForm } from 'react-hook-form';
import { Link, useNavigate } from 'react-router';
import { z } from 'zod';
import { Button, Field, Notice } from '~/components/ui';
import { MfaSetup } from '~/features/account/mfa-setup';
import { api, rememberCsrf, unwrap, type Schemas } from '~/lib/api';
import { showProblem } from '~/lib/forms';
import { code, email, indianMobile } from '~/lib/schemas';
import { homePath } from '~/lib/session';

type Result = Schemas['SignInResult'];
type Method = 'code' | 'email' | 'staff';
const methods: [Method, string][] = [['code', 'Mobile code'], ['email', 'Email'], ['staff', 'Staff password']];
type Step = { at: 'start' } | { at: 'mfa'; challengeId: string } | { at: 'setup' } | { at: 'choose'; experiences: Schemas['Experience'][] };

/** Every way to sign in. `only` limits it, as on the Super Admin page and in registration. */
export function SignIn({ only, next, onDone }: { only?: Method; next?: string | null; onDone?: () => void }) {
  const [method, setMethod] = useState<Method>(only ?? 'code');
  const [step, setStep] = useState<Step>({ at: 'start' });
  const navigate = useNavigate();
  const queries = useQueryClient();

  async function finish(result: Result) {
    rememberCsrf(result.csrfToken);
    if (result.next === 'MFA' && result.mfaChallengeId) return setStep({ at: 'mfa', challengeId: result.mfaChallengeId });
    if (result.next === 'MFA_SETUP') return setStep({ at: 'setup' });
    if (result.next === 'CHOOSE_EXPERIENCE') return setStep({ at: 'choose', experiences: result.experiences ?? [] });
    await queries.resetQueries({ queryKey: ['me'] });
    if (onDone) return onDone();
    void navigate(next ?? homePath[result.experience?.homeScreen ?? 'CUSTOMER'], { replace: true });
  }

  if (step.at === 'mfa') return <MfaStep challengeId={step.challengeId} onResult={finish} />;
  if (step.at === 'choose') return <ChooseStep experiences={step.experiences} onResult={finish} />;
  if (step.at === 'setup') {
    return (
      <div className="space-y-4">
        <p>Your account needs two-step sign-in. Set it up once to continue.</p>
        <MfaSetup onDone={async () => finish(await unwrap(api.POST('/auth/experience', { body: { kind: 'PLATFORM' } })))} />
      </div>
    );
  }
  return (
    <div>
      {!only && (
        <div role="group" aria-label="How to sign in" className="mb-6 grid grid-cols-3 overflow-hidden rounded-control border border-line">
          {methods.map(([value, label]) => (
            <button key={value} type="button" aria-pressed={method === value} onClick={() => setMethod(value)}
              className={`min-h-12 px-1 text-sm font-semibold ${method === value ? 'bg-ink text-bg' : 'bg-surface'}`}>{label}</button>
          ))}
        </div>
      )}
      {method === 'code' && <CodeForm onResult={finish} />}
      {method === 'email' && <EmailForm onResult={finish} />}
      {method === 'staff' && <StaffForm onResult={finish} />}
    </div>
  );
}
type Props = { onResult: (r: Result) => Promise<void> | void };

const emailForm = z.object({ email, password: z.string().min(1, 'Enter your password') });
function EmailForm({ onResult }: Props) {
  const { register, handleSubmit, setError, formState: { errors, isSubmitting } } = useForm({ resolver: zodResolver(emailForm), defaultValues: { email: '', password: '' } });
  return (
    <form noValidate className="space-y-4" onSubmit={handleSubmit(async (body) => {
      try { await onResult(await unwrap(api.POST('/auth/email', { body }))); } catch (e) { showProblem(e, setError, ['email', 'password']); }
    })}>
      {errors.root && <Notice tone="error">{errors.root.message}</Notice>}
      <Field label="Email" type="email" autoComplete="username" error={errors.email?.message} {...register('email')} />
      <Field label="Password" type="password" autoComplete="current-password" error={errors.password?.message} {...register('password')} />
      <Button type="submit" busy={isSubmitting} className="w-full">Sign in</Button>
      <Link to="/forgot-password" className="inline-block py-2 underline">Forgot password</Link>
    </form>
  );
}

const staffForm = z.object({ phone: indianMobile, password: z.string().min(1, 'Enter your password') });
function StaffForm({ onResult }: Props) {
  const { register, handleSubmit, setError, formState: { errors, isSubmitting } } = useForm({ resolver: zodResolver(staffForm), defaultValues: { phone: '', password: '' } });
  return (
    <form noValidate className="space-y-4" onSubmit={handleSubmit(async (body) => {
      try { await onResult(await unwrap(api.POST('/auth/staff', { body }))); } catch (e) { showProblem(e, setError, ['phone', 'password']); }
    })}>
      {errors.root && <Notice tone="error">{errors.root.message}</Notice>}
      <Field label="Mobile number" type="tel" inputMode="tel" autoComplete="username" error={errors.phone?.message} {...register('phone')} />
      <Field label="Password" type="password" autoComplete="current-password" error={errors.password?.message} {...register('password')} />
      <Button type="submit" busy={isSubmitting} className="w-full">Sign in</Button>
    </form>
  );
}

const phoneForm = z.object({ phone: indianMobile });
function CodeForm({ onResult }: Props) {
  const [sent, setSent] = useState<{ phone: string; wait: number } | null>(null);
  const { register, handleSubmit, setError, formState: { errors, isSubmitting } } = useForm({ resolver: zodResolver(phoneForm), defaultValues: { phone: '' } });
  const send = async (phone: string) => {
    const r = await unwrap(api.POST('/auth/codes', { body: { phone, purpose: 'SIGN_IN' } }));
    setSent({ phone, wait: r.resendInSeconds });
  };
  if (sent) return <CodeEntry key={sent.phone} {...sent} onResend={() => send(sent.phone)} onBack={() => setSent(null)} onResult={onResult} />;
  return (
    <form noValidate className="space-y-4" onSubmit={handleSubmit(async ({ phone }) => {
      try { await send(phone); } catch (e) { showProblem(e, setError, ['phone']); }
    })}>
      {errors.root && <Notice tone="error">{errors.root.message}</Notice>}
      <Field label="Mobile number" hint="We will text you a 6-digit code." type="tel" inputMode="tel" autoComplete="tel" error={errors.phone?.message} {...register('phone')} />
      <Button type="submit" busy={isSubmitting} className="w-full">Send code</Button>
    </form>
  );
}

const codeForm = z.object({ code });
function CodeEntry({ phone, wait, onResend, onBack, onResult }: Props & { phone: string; wait: number; onResend: () => Promise<void>; onBack: () => void }) {
  const [left, setLeft] = useState(wait);
  const { register, handleSubmit, setError, formState: { errors, isSubmitting } } = useForm({ resolver: zodResolver(codeForm), defaultValues: { code: '' } });
  useEffect(() => {
    if (left <= 0) return;
    const timer = setTimeout(() => setLeft(left - 1), 1000);
    return () => clearTimeout(timer);
  }, [left]);
  return (
    <form noValidate className="space-y-4" onSubmit={handleSubmit(async (v) => {
      try { await onResult(await unwrap(api.POST('/auth/codes/verify', { body: { phone, code: v.code } }))); } catch (e) { showProblem(e, setError, ['code']); }
    })}>
      {errors.root && <Notice tone="error">{errors.root.message}</Notice>}
      <Field label="Code" hint={`Sent to ${phone}`} inputMode="numeric" autoComplete="one-time-code" autoFocus maxLength={6} error={errors.code?.message} {...register('code')} />
      <Button type="submit" busy={isSubmitting} className="w-full">Continue</Button>
      <div className="flex justify-between">
        <button type="button" className="min-h-12 underline" onClick={onBack}>Change number</button>
        <button type="button" className="min-h-12 underline disabled:no-underline disabled:opacity-70" disabled={left > 0} onClick={async () => {
          try { await onResend(); setLeft(wait); } catch (e) { showProblem(e, setError, []); }
        }}>{left > 0 ? `Send again in ${left}s` : 'Send again'}</button>
      </div>
    </form>
  );
}

const mfaForm = z.object({ code: z.string().trim().min(6, 'Enter the code') });
function MfaStep({ challengeId, onResult }: Props & { challengeId: string }) {
  const { register, handleSubmit, setError, formState: { errors, isSubmitting } } = useForm({ resolver: zodResolver(mfaForm), defaultValues: { code: '' } });
  return (
    <form noValidate className="space-y-4" onSubmit={handleSubmit(async (v) => {
      try { await onResult(await unwrap(api.POST('/auth/mfa', { body: { challengeId, code: v.code } }))); } catch (e) { showProblem(e, setError, ['code']); }
    })}>
      {errors.root && <Notice tone="error">{errors.root.message}</Notice>}
      <Field label="Authenticator code" hint="Or one of your recovery codes." autoComplete="one-time-code" autoFocus error={errors.code?.message} {...register('code')} />
      <Button type="submit" busy={isSubmitting} className="w-full">Continue</Button>
    </form>
  );
}

function ChooseStep({ experiences, onResult }: Props & { experiences: Schemas['Experience'][] }) {
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  return (
    <div className="space-y-3">
      <h2 className="text-xl font-bold">Where do you want to go?</h2>
      {error && <Notice tone="error">{error}</Notice>}
      {experiences.map((x) => (
        <button key={x.tenantId ?? x.kind} type="button" disabled={busy} className="block min-h-16 w-full rounded-card border border-line bg-surface px-4 py-3 text-left"
          onClick={async () => {
            setBusy(true);
            try { await onResult(await unwrap(api.POST('/auth/experience', { body: { kind: x.kind, tenantId: x.tenantId } }))); }
            catch (e) { setError((e as Error).message); setBusy(false); }
          }}>
          <strong className="block text-lg">{x.kind === 'CUSTOMER' ? 'Order food' : x.kind === 'PLATFORM' ? 'Super Admin' : x.restaurantName}</strong>
          <span className="text-ink-soft">{x.kind === 'CUSTOMER' ? 'As a customer' : x.role}</span>
        </button>
      ))}
    </div>
  );
}
