import { useState } from 'react';
import { Link } from 'react-router';
import { PlainPage, privateMeta } from '~/components/plain-page';
import { Notice } from '~/components/ui';
import { NewPassword } from '~/features/auth/new-password';
import { api, body } from '~/lib/api';
import { useLinkToken } from '~/lib/use-link-token';

export const meta = privateMeta('Set a new password');

export default function ResetPassword() {
  const token = useLinkToken();
  const [done, setDone] = useState(false);
  return (
    <PlainPage title="Set a new password">
      {done ? <div className="space-y-4"><Notice tone="success">Your password is changed. Other devices were signed out.</Notice><Link to="/login" className="font-semibold underline">Sign in</Link></div>
        : token === null ? <Notice tone="error">This link is incomplete. Open it again from the email.</Notice>
          : token && <NewPassword label="Save password" onSubmit={async ({ newPassword }) => { await body(api.POST('/auth/password-reset/confirm', { body: { token, newPassword } })); setDone(true); }} />}
    </PlainPage>
  );
}
