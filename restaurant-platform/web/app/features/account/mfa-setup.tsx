import { zodResolver } from '@hookform/resolvers/zod';
import { useMutation } from '@tanstack/react-query';
import QRCode from 'qrcode';
import { useEffect, useState } from 'react';
import { useForm } from 'react-hook-form';
import { z } from 'zod';
import { Button, Field, Loading, Notice } from '~/components/ui';
import { api, unwrap } from '~/lib/api';
import { showProblem } from '~/lib/forms';
import { code } from '~/lib/schemas';

const form = z.object({ code });

export function MfaSetup({ onDone }: { onDone: () => Promise<void> | void }) {
  const [codes, setCodes] = useState<string[] | null>(null);
  const [picture, setPicture] = useState('');
  const start = useMutation({
    mutationFn: () => unwrap(api.POST('/me/mfa')),
    onSuccess: async (s) => setPicture(await QRCode.toDataURL(s.otpauthUri, { margin: 2, width: 220 })),
  });
  const { mutate } = start;
  useEffect(() => mutate(), [mutate]);
  const { register, handleSubmit, setError, formState: { errors, isSubmitting } } = useForm({ resolver: zodResolver(form), defaultValues: { code: '' } });

  if (codes) {
    return (
      <div className="space-y-4">
        <Notice tone="success">Two-step sign-in is on.</Notice>
        <p>Keep these recovery codes somewhere safe. Each works once if you lose your phone. They will not be shown again.</p>
        <ul className="grid grid-cols-2 gap-2 rounded-card border border-line p-4 font-mono">{codes.map((c) => <li key={c}>{c}</li>)}</ul>
        <Button onClick={() => void onDone()}>I have saved them</Button>
      </div>
    );
  }
  if (start.isError) return <div className="space-y-3"><Notice tone="error">{start.error.message}</Notice><Button onClick={() => start.mutate()}>Try again</Button></div>;
  if (!start.data) return <Loading rows={2} />;
  return (
    <form noValidate className="space-y-4" onSubmit={handleSubmit(async (body) => {
      try { setCodes((await unwrap(api.POST('/me/mfa/confirm', { body }))).codes); } catch (e) { showProblem(e, setError, ['code']); }
    })}>
      <p>Scan this with an authenticator app, then enter the code it shows.</p>
      {picture && <img src={picture} alt="QR code for your authenticator app" width={220} height={220} className="rounded-card border border-line" />}
      <p className="text-sm text-ink-soft">Cannot scan? Enter this key: <span className="break-all font-mono text-ink">{start.data.secret}</span></p>
      {errors.root && <Notice tone="error">{errors.root.message}</Notice>}
      <Field label="6-digit code" inputMode="numeric" autoComplete="one-time-code" maxLength={6} error={errors.code?.message} {...register('code')} />
      <Button type="submit" busy={isSubmitting}>Turn on</Button>
    </form>
  );
}
