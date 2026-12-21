import { useMutation } from '@tanstack/react-query';
import { useState } from 'react';
import { Button, Dialog, Field, Notice } from './ui';

/** Every risky action asks for a reason, which goes to the audit log. */
export function ReasonDialog({ title, text, label, danger, min = 3, act, onClose, onDone }: { title: string; text: string; label: string; danger?: boolean; min?: number; act: (reason: string) => Promise<unknown>; onClose: () => void; onDone: () => void }) {
  const [reason, setReason] = useState('');
  const go = useMutation({ mutationFn: () => act(reason.trim()), onSuccess: onDone });
  return (
    <Dialog title={title} onClose={onClose}>
      <p>{text}</p>
      {go.isError && <Notice tone="error">{go.error.message}</Notice>}
      <Field label="Reason" hint={`At least ${min} characters. Kept in the audit log.`} value={reason} onChange={(e) => setReason(e.target.value)} />
      <div className="flex gap-3">
        <Button look={danger ? 'danger' : 'primary'} busy={go.isPending} disabled={reason.trim().length < min} onClick={() => go.mutate()}>{label}</Button>
        <Button look="secondary" onClick={onClose}>Cancel</Button>
      </div>
    </Dialog>
  );
}
