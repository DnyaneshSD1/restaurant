import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { useNavigate } from 'react-router';
import { PlainPage, privateMeta } from '~/components/plain-page';
import { QueryView } from '~/components/query-view';
import { Button, Loading, Notice } from '~/components/ui';
import { SignIn } from '~/features/auth/sign-in';
import { RegistrationForm } from '~/features/registration/registration-form';
import { api, ApiError, rememberCsrf, unwrap } from '~/lib/api';
import { useMe } from '~/lib/session';

export const meta = privateMeta('Register your restaurant');
const key = 'registration';
const remember = (id: string) => { try { sessionStorage.setItem(key, id); } catch { /* private mode: the email link still works */ } };
const recall = () => { try { return sessionStorage.getItem(key); } catch { return null; } };

export default function Register() {
  const me = useMe();
  const [id, setId] = useState(recall);
  if (me.isPending) return <PlainPage title="Register your restaurant" wide><Loading /></PlainPage>;
  if (me.isError && !(me.error instanceof ApiError && me.error.status === 401)) return <PlainPage title="Register your restaurant"><Notice tone="error">{me.error.message}</Notice></PlainPage>;
  if (me.isError) return <PlainPage title="Register your restaurant"><p className="mb-6">First, confirm your mobile number.</p><SignIn only="code" onDone={() => {}} /></PlainPage>;
  if (id) return <Progress id={id} />;
  return (
    <PlainPage title="Register your restaurant" wide>
      <RegistrationForm ownerPhone={me.data.phone} label="Send registration" onSubmit={async (r) => {
        const made = await unwrap(api.POST('/registrations', { body: r }));
        remember(made.id);
        setId(made.id);
      }} />
    </PlainPage>
  );
}

function Progress({ id }: { id: string }) {
  const navigate = useNavigate();
  const [error, setError] = useState('');
  const q = useQuery({ queryKey: ['registration', id], queryFn: () => unwrap(api.GET('/registrations/{id}', { params: { path: { id } } })), refetchInterval: (x) => (x.state.data?.status === 'SUBMITTED' ? 30_000 : false) });
  return (
    <PlainPage title="Your registration">
      <QueryView query={q}>{(r) => (
        <div className="space-y-4">
          {r.status === 'SUBMITTED' && <><Notice>{r.restaurantName} is waiting for approval.</Notice><p>We email you when it is decided. This page also updates by itself.</p></>}
          {r.status === 'REJECTED' && <Notice tone="error">{r.restaurantName} was not approved. {r.reason}</Notice>}
          {r.status === 'APPROVED' && (
            <>
              <Notice tone="success">{r.restaurantName} is approved.</Notice>
              {error && <Notice tone="error">{error}</Notice>}
              <Button onClick={async () => {
                try {
                  rememberCsrf((await unwrap(api.POST('/auth/experience', { body: { kind: 'STAFF', tenantId: r.tenantId } }))).csrfToken);
                  window.location.assign('/restaurant/dashboard');
                } catch (e) { setError((e as Error).message); }
              }}>Open your restaurant</Button>
            </>
          )}
        </div>
      )}</QueryView>
      <button type="button" className="mt-6 min-h-12 underline" onClick={() => void navigate('/account')}>My account</button>
    </PlainPage>
  );
}
