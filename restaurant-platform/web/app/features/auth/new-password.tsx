import { zodResolver } from '@hookform/resolvers/zod';
import { useForm } from 'react-hook-form';
import { z } from 'zod';
import { Button, Field, Notice } from '~/components/ui';
import { showProblem } from '~/lib/forms';
import { newPassword } from '~/lib/schemas';

const base = { newPassword, again: z.string() };
const same = (v: { newPassword: string; again: string }) => v.newPassword === v.again;
const mismatch = { path: ['again'], message: 'The passwords do not match' };
const withName = z.object({ fullName: z.string().trim().min(2, 'Enter your name'), ...base }).refine(same, mismatch);
const withoutName = z.object({ fullName: z.string(), ...base }).refine(same, mismatch);

/** Used for resets and for accepting an invitation, which also asks for a name. */
export function NewPassword({ askName, label, onSubmit }: { askName?: boolean; label: string; onSubmit: (v: { fullName: string; newPassword: string }) => Promise<void> }) {
  const { register, handleSubmit, setError, formState: { errors, isSubmitting } } = useForm({
    resolver: zodResolver(askName ? withName : withoutName), defaultValues: { fullName: '', newPassword: '', again: '' },
  });
  return (
    <form noValidate className="space-y-4" onSubmit={handleSubmit(async (v) => {
      try { await onSubmit(v); } catch (e) { showProblem(e, setError, ['fullName', 'newPassword']); }
    })}>
      {errors.root && <Notice tone="error">{errors.root.message}</Notice>}
      {askName && <Field label="Your name" autoComplete="name" error={errors.fullName?.message} {...register('fullName')} />}
      <Field label="New password" hint="At least 10 characters. A short sentence works well." type="password" autoComplete="new-password" error={errors.newPassword?.message} {...register('newPassword')} />
      <Field label="Type it again" type="password" autoComplete="new-password" error={errors.again?.message} {...register('again')} />
      <Button type="submit" busy={isSubmitting} className="w-full">{label}</Button>
    </form>
  );
}
