import type { FieldValues, Path, UseFormSetError } from 'react-hook-form';
import { ApiError } from './api';

/** Puts each server message beside its field, and anything else above the form. */
export function showProblem<T extends FieldValues>(error: unknown, setError: UseFormSetError<T>, known: string[]) {
  const fields = error instanceof ApiError ? (error.problem.fields ?? []) : [];
  const matched = fields.filter((f) => known.includes(f.field));
  for (const f of matched) setError(f.field as Path<T>, { message: f.message });
  if (matched.length === 0) setError('root', { message: error instanceof Error ? error.message : 'Something went wrong. Please try again.' });
}
