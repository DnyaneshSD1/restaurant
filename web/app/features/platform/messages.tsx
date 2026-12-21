import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { QueryView } from '~/components/query-view';
import { Button, Field, Notice } from '~/components/ui';
import { api, unwrap, type Schemas } from '~/lib/api';

type Template = Schemas['Template'];
const channels: Record<Template['channel'], string> = { IN_APP: 'In the app', PUSH: 'Phone notification', EMAIL: 'Email', SMS: 'Text message' };
/** The names in braces, which code fills in. Changing them would send broken messages, so the server refuses. */
export const valuesIn = (text: string) => [...new Set([...text.matchAll(/\{([a-zA-Z]+)\}/g)].map((m) => m[1]!))].sort();

/** Super Admin rewords the messages people receive. */
export function Messages() {
  const q = useQuery({ queryKey: ['admin', 'templates'], queryFn: () => unwrap(api.GET('/admin/templates')) });
  return (
    <div className="max-w-3xl">
      <h1 className="mb-2 text-3xl font-bold">Messages</h1>
      <p className="mb-6 text-ink-soft">The wording of what restaurants, staff and guests receive. Words in braces are filled in for each message and must stay. Registered text messages are changed with the operators first.</p>
      <QueryView query={q}>{(list) => (
        <ul className="divide-y divide-line border-y border-line">{list.map((t) => <li key={`${t.code}/${t.channel}`} className="py-5"><TemplateRow template={t} /></li>)}</ul>
      )}</QueryView>
    </div>
  );
}

function TemplateRow({ template: t }: { template: Template }) {
  const queries = useQueryClient();
  const [subject, setSubject] = useState(t.subject ?? '');
  const [text, setText] = useState(t.body);
  const needed = valuesIn(t.body);
  const missing = needed.filter((v) => !valuesIn(text).includes(v));
  const extra = valuesIn(text).filter((v) => !needed.includes(v));
  const save = useMutation({
    mutationFn: () => unwrap(api.PUT('/admin/templates/{code}', { params: { path: { code: t.code } }, body: { code: t.code, channel: t.channel, subject: t.channel === 'EMAIL' ? subject : undefined, body: text } })),
    onSuccess: () => queries.invalidateQueries({ queryKey: ['admin', 'templates'] }),
  });
  const changed = text !== t.body || (t.channel === 'EMAIL' && subject !== (t.subject ?? ''));
  const problem = missing.length ? `Put back ${missing.map((v) => `{${v}}`).join(', ')}.` : extra.length ? `${extra.map((v) => `{${v}}`).join(', ')} cannot be filled in here.` : undefined;
  return (
    <form className="space-y-3" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
      <h2 className="font-bold">{t.code} <span className="font-normal text-ink-soft">· {channels[t.channel]}</span></h2>
      {t.channel === 'EMAIL' && <Field label="Subject" value={subject} onChange={(e) => setSubject(e.target.value)} />}
      <label className="block">
        <span className="font-semibold">Text</span>
        <textarea value={text} onChange={(e) => setText(e.target.value)} rows={3} disabled={!!t.dltTemplateRef} aria-invalid={!!problem}
          className={`mt-1 block w-full rounded-control border bg-surface px-3 py-2 ${problem ? 'border-danger' : 'border-line'}`} />
        {problem && <span className="mt-1 block text-sm font-semibold text-danger">{problem}</span>}
        {t.dltTemplateRef && <span className="mt-1 block text-sm text-ink-soft">Registered with the operators as {t.dltTemplateRef}.</span>}
      </label>
      {save.isError && <Notice tone="error">{save.error.message}</Notice>}
      {save.isSuccess && !changed && <Notice tone="success">Saved.</Notice>}
      {!t.dltTemplateRef && <Button type="submit" look="secondary" busy={save.isPending} disabled={!changed || !!problem}>Save</Button>}
    </form>
  );
}
