import { useQueryClient } from '@tanstack/react-query';
import { useNavigate } from 'react-router';
import { PlainPage, privateMeta } from '~/components/plain-page';
import { Notice } from '~/components/ui';
import { NewPassword } from '~/features/auth/new-password';
import { api, rememberCsrf, unwrap } from '~/lib/api';
import { homePath } from '~/lib/session';
import { useLinkToken } from '~/lib/use-link-token';

export const meta = privateMeta('Accept your invitation');

export default function Invite() {
  const token = useLinkToken();
  const navigate = useNavigate();
  const queries = useQueryClient();
  return (
    <PlainPage title="Accept your invitation">
      {token === null && <Notice tone="error">This link is incomplete. Open it again from the message.</Notice>}
      {token && <NewPassword askName label="Join" onSubmit={async ({ fullName, newPassword }) => {
        const result = await unwrap(api.POST('/invitations/accept', { body: { token, fullName, password: newPassword } }));
        rememberCsrf(result.csrfToken);
        await queries.resetQueries({ queryKey: ['me'] });
        void navigate(homePath[result.experience?.homeScreen ?? 'PORTAL'], { replace: true });
      }} />}
    </PlainPage>
  );
}
