import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState, type ReactNode } from 'react';
import { useNavigate } from 'react-router';
import { QueryView } from '~/components/query-view';
import { Button, Dialog, Field, Notice } from '~/components/ui';
import { api, body, unwrap } from '~/lib/api';
import type { Me } from '~/lib/session';
import { MfaSetup } from './mfa-setup';

const Section = ({ title, children }: { title: string; children: ReactNode }) => (
  <section className="border-t border-line py-8"><h2 className="mb-4 text-xl font-bold">{title}</h2>{children}</section>
);
const when = (iso: string) => new Intl.DateTimeFormat('en-IN', { dateStyle: 'medium', timeStyle: 'short', timeZone: 'Asia/Kolkata' }).format(new Date(iso));

export function Account({ me }: { me: Me }) {
  return (
    <div className="max-w-2xl">
      <h1 className="mb-6 text-3xl font-bold">My account</h1>
      <Profile me={me} />
      <TwoStep me={me} />
      <Sessions />
      <Marketing />
      <MyData />
    </div>
  );
}

function Profile({ me }: { me: Me }) {
  const queries = useQueryClient();
  const [name, setName] = useState(me.fullName ?? '');
  const save = useMutation({
    mutationFn: () => unwrap(api.PATCH('/me', { body: { fullName: name.trim() } })),
    onSuccess: (next) => queries.setQueryData(['me'], next),
  });
  return (
    <form className="space-y-4 pb-8" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
      <Field label="Full name" autoComplete="name" required minLength={2} value={name} onChange={(e) => setName(e.target.value)} />
      <p className="text-ink-soft">{[me.phone, me.email].filter(Boolean).join(', ')}</p>
      {save.isError && <Notice tone="error">{save.error.message}</Notice>}
      {save.isSuccess && <Notice tone="success">Saved.</Notice>}
      <Button type="submit" busy={save.isPending} disabled={name.trim().length < 2}>Save</Button>
    </form>
  );
}

function TwoStep({ me }: { me: Me }) {
  const queries = useQueryClient();
  const [open, setOpen] = useState(false);
  const [code, setCode] = useState('');
  const done = async () => { setOpen(false); await queries.invalidateQueries({ queryKey: ['me'] }); };
  const stop = useMutation({ mutationFn: () => body(api.DELETE('/me/mfa', { params: { header: { 'X-Mfa-Code': code } } })), onSuccess: done });
  return (
    <Section title="Two-step sign-in">
      {!me.mfaEnabled && !open && <div className="space-y-4"><p>Add a code from your phone to each email sign-in.</p><Button onClick={() => setOpen(true)}>Set up</Button></div>}
      {!me.mfaEnabled && open && <MfaSetup onDone={done} />}
      {me.mfaEnabled && (
        <div className="space-y-4">
          <p>Two-step sign-in is on.</p>
          {me.experience.kind !== 'PLATFORM' && <Button look="secondary" onClick={() => setOpen(true)}>Turn off</Button>}
          {open && (
            <Dialog title="Turn off two-step sign-in?" onClose={() => setOpen(false)}>
              <p>Your account will be protected by your password alone.</p>
              {stop.isError && <Notice tone="error">{stop.error.message}</Notice>}
              <Field label="Authenticator code" value={code} onChange={(e) => setCode(e.target.value)} />
              <div className="flex gap-3"><Button look="danger" busy={stop.isPending} disabled={code.length < 6} onClick={() => stop.mutate()}>Turn off</Button><Button look="secondary" onClick={() => setOpen(false)}>Keep it on</Button></div>
            </Dialog>
          )}
        </div>
      )}
    </Section>
  );
}

function Sessions() {
  const queries = useQueryClient();
  const list = useQuery({ queryKey: ['sessions'], queryFn: () => unwrap(api.GET('/me/sessions')) });
  const end = useMutation({
    mutationFn: (id: string) => body(api.DELETE('/me/sessions/{id}', { params: { path: { id } } })),
    onSuccess: () => queries.invalidateQueries({ queryKey: ['sessions'] }),
  });
  return (
    <Section title="Signed-in devices">
      {end.isError && <Notice tone="error">{end.error.message}</Notice>}
      <QueryView query={list}>{(sessions) => (
        <ul className="divide-y divide-line">
          {sessions.map((s) => (
            <li key={s.id} className="flex min-h-16 items-center justify-between gap-4">
              <span><strong className="block">{s.deviceName ?? 'Unknown device'}</strong><span className="text-sm text-ink-soft">Since {when(s.createdAt)}</span></span>
              {s.current ? <span className="font-semibold">This device</span>
                : <Button look="secondary" busy={end.isPending && end.variables === s.id} onClick={() => end.mutate(s.id)} aria-label={`Sign out ${s.deviceName ?? 'unknown device'}`}>Sign out</Button>}
            </li>
          ))}
        </ul>
      )}</QueryView>
    </Section>
  );
}

const offers = { purpose: 'OFFERS', noticeVersion: '2026-12' };
function Marketing() {
  const queries = useQueryClient();
  const list = useQuery({ queryKey: ['consents'], queryFn: () => unwrap(api.GET('/me/consents')) });
  const set = useMutation({
    mutationFn: (granted: boolean) => unwrap(api.POST('/me/consents', { body: { ...offers, granted } })),
    onSuccess: () => queries.invalidateQueries({ queryKey: ['consents'] }),
  });
  return (
    <Section title="Messages">
      {set.isError && <Notice tone="error">{set.error.message}</Notice>}
      <QueryView query={list}>{(consents) => (
        <label className="flex min-h-12 items-center gap-3">
          <input type="checkbox" className="size-6 accent-accent" disabled={set.isPending} checked={consents.find((c) => c.purpose === offers.purpose)?.granted ?? false} onChange={(e) => set.mutate(e.target.checked)} />
          Send me offers from restaurants I have ordered from
        </label>
      )}</QueryView>
    </Section>
  );
}

function MyData() {
  const [asking, setAsking] = useState(false);
  const navigate = useNavigate();
  const queries = useQueryClient();
  const download = useMutation({
    mutationFn: () => unwrap(api.GET('/me/data-export')),
    onSuccess: (data) => {
      const url = URL.createObjectURL(new Blob([JSON.stringify(data, null, 2)], { type: 'application/json' }));
      Object.assign(document.createElement('a'), { href: url, download: 'my-data.json' }).click();
      URL.revokeObjectURL(url);
    },
  });
  const erase = useMutation({
    mutationFn: () => body(api.DELETE('/me')),
    // Leave first. Forgetting the person while this page is open would send them to sign-in instead.
    onSuccess: async () => { await navigate('/', { replace: true }); queries.clear(); },
  });
  return (
    <Section title="My data">
      <p className="mb-4">Download everything we hold about you, or erase your account. Bills are kept for tax law, without your name.</p>
      {download.isError && <Notice tone="error">{download.error.message}</Notice>}
      <div className="flex flex-wrap gap-3">
        <Button look="secondary" busy={download.isPending} onClick={() => download.mutate()}>Download my data</Button>
        <Button look="danger" onClick={() => setAsking(true)}>Erase my account</Button>
      </div>
      {asking && (
        <Dialog title="Erase your account?" onClose={() => setAsking(false)}>
          <p>Your name, number, email and addresses are deleted from every restaurant. This cannot be undone.</p>
          {erase.isError && <Notice tone="error">{erase.error.message}</Notice>}
          <div className="flex gap-3"><Button look="danger" busy={erase.isPending} onClick={() => erase.mutate()}>Erase for good</Button><Button look="secondary" onClick={() => setAsking(false)}>Cancel</Button></div>
        </Dialog>
      )}
    </Section>
  );
}
