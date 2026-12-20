import { zodResolver } from '@hookform/resolvers/zod';
import { useState } from 'react';
import { useForm } from 'react-hook-form';
import { z } from 'zod';
import { PlainPage, privateMeta } from '~/components/plain-page';
import { Button, Field, Notice } from '~/components/ui';
import { api, body } from '~/lib/api';
import { showProblem } from '~/lib/forms';
import { email } from '~/lib/schemas';

export const meta = privateMeta('Forgot password');
const form = z.object({ email });

export default function ForgotPassword() {
  const [sent, setSent] = useState(false);
  const { register, handleSubmit, setError, formState: { errors, isSubmitting } } = useForm({ resolver: zodResolver(form), defaultValues: { email: '' } });
  return (
    <PlainPage title="Forgot password">
      {sent ? <Notice tone="success">If that address has an account, a link is on its way. It works for 30 minutes.</Notice> : (
        <form noValidate className="space-y-4" onSubmit={handleSubmit(async (v) => {
          try { await body(api.POST('/auth/password-reset', { body: v })); setSent(true); } catch (e) { showProblem(e, setError, ['email']); }
        })}>
          {errors.root && <Notice tone="error">{errors.root.message}</Notice>}
          <Field label="Email" type="email" autoComplete="username" error={errors.email?.message} {...register('email')} />
          <Button type="submit" busy={isSubmitting} className="w-full">Send me a link</Button>
        </form>
      )}
    </PlainPage>
  );
}
