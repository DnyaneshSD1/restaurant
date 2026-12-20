import { useEffect, useId, useRef, type ButtonHTMLAttributes, type InputHTMLAttributes, type ReactNode, type SelectHTMLAttributes } from 'react';

const looks = {
  primary: 'bg-accent text-on-accent',
  secondary: 'border border-line bg-surface text-ink',
  danger: 'bg-danger text-on-danger',
};

export function Button({ look = 'primary', busy, className = '', children, ...props }: ButtonHTMLAttributes<HTMLButtonElement> & { look?: keyof typeof looks; busy?: boolean }) {
  return (
    <button type="button" {...props} disabled={props.disabled || busy} aria-busy={busy || undefined}
      className={`min-h-12 rounded-control px-5 font-semibold transition-opacity hover:opacity-90 disabled:opacity-50 ${looks[look]} ${className}`}>
      {children}
    </button>
  );
}

const control = 'mt-1 block min-h-12 w-full rounded-control border bg-surface px-3 text-base text-ink';

function Wrap({ id, label, hint, error, children }: { id: string; label: string; hint?: string; error?: string; children: ReactNode }) {
  return (
    <div>
      <label htmlFor={id} className="font-semibold">{label}</label>
      {children}
      {hint && <p id={`${id}-hint`} className="mt-1 text-sm text-ink-soft">{hint}</p>}
      {error && <p id={`${id}-error`} className="mt-1 text-sm font-semibold text-danger">{error}</p>}
    </div>
  );
}
const described = (id: string, hint?: string, error?: string) => [error && `${id}-error`, hint && `${id}-hint`].filter(Boolean).join(' ') || undefined;

export function Field({ label, hint, error, ...props }: InputHTMLAttributes<HTMLInputElement> & { label: string; hint?: string; error?: string }) {
  const id = useId();
  return (
    <Wrap {...{ id, label, hint, error }}>
      <input {...props} id={id} aria-invalid={!!error} aria-describedby={described(id, hint, error)} className={`${control} ${error ? 'border-danger' : 'border-line'}`} />
    </Wrap>
  );
}

export function Choice({ label, hint, error, children, ...props }: SelectHTMLAttributes<HTMLSelectElement> & { label: string; hint?: string; error?: string }) {
  const id = useId();
  return (
    <Wrap {...{ id, label, hint, error }}>
      <select {...props} id={id} aria-invalid={!!error} aria-describedby={described(id, hint, error)} className={`${control} ${error ? 'border-danger' : 'border-line'}`}>{children}</select>
    </Wrap>
  );
}

export function Notice({ tone = 'info', children }: { tone?: 'info' | 'error' | 'success'; children: ReactNode }) {
  const look = { info: 'border-line', error: 'border-danger text-danger', success: 'border-ready text-ready' }[tone];
  return <div role={tone === 'error' ? 'alert' : 'status'} className={`rounded-control border bg-surface px-4 py-3 font-semibold ${look}`}>{children}</div>;
}

export function Loading({ label = 'Loading', rows = 3 }: { label?: string; rows?: number }) {
  return (
    <div role="status" className="space-y-3">
      <span className="sr-only">{label}</span>
      {Array.from({ length: rows }, (_, i) => <div key={i} aria-hidden className="h-16 animate-pulse rounded-card border border-line opacity-40" />)}
    </div>
  );
}

/** A question that interrupts. Escape and Cancel both close it without acting. */
export function Dialog({ title, onClose, children }: { title: string; onClose: () => void; children: ReactNode }) {
  const ref = useRef<HTMLDialogElement>(null);
  const id = useId();
  useEffect(() => { ref.current?.showModal(); }, []);
  return (
    <dialog ref={ref} aria-labelledby={id} onClose={onClose} className="m-auto w-[min(30rem,calc(100vw-2rem))] rounded-card border border-line bg-surface p-6 text-ink backdrop:bg-black/60">
      <h2 id={id} className="text-xl font-bold">{title}</h2>
      <div className="mt-3 space-y-4">{children}</div>
    </dialog>
  );
}
