import { zodResolver } from '@hookform/resolvers/zod';
import { useForm } from 'react-hook-form';
import type { z } from 'zod';
import { Button, Choice, Field, Notice } from '~/components/ui';
import type { Schemas } from '~/lib/api';
import { showProblem } from '~/lib/forms';
import { registration, states } from '~/lib/schemas';

type Values = z.input<typeof registration>;
const fields = ['restaurantName', 'ownerName', 'ownerEmail', 'ownerPhone', 'address.line1', 'address.city', 'address.stateCode', 'address.pinCode', 'cuisines', 'gstin', 'fssaiLicence', 'plan', 'cycle'];

/** Used by owners registering themselves and by Super Admin creating a restaurant. */
export function RegistrationForm({ ownerPhone = '', label, onSubmit }: { ownerPhone?: string; label: string; onSubmit: (r: Schemas['Registration']) => Promise<void> }) {
  const { register, handleSubmit, setError, formState: { errors, isSubmitting } } = useForm<Values, unknown, z.output<typeof registration>>({
    resolver: zodResolver(registration),
    defaultValues: { restaurantName: '', ownerName: '', ownerEmail: '', ownerPhone, address: { line1: '', city: '', stateCode: '', pinCode: '' }, cuisines: '', gstin: '', fssaiLicence: '', plan: 'BASIC', cycle: 'MONTHLY' },
  });
  const group = 'grid gap-4 sm:grid-cols-2';
  return (
    <form noValidate className="space-y-8" onSubmit={handleSubmit(async (v) => {
      try { await onSubmit(v); } catch (e) { showProblem(e, setError, fields); }
    })}>
      {errors.root && <Notice tone="error">{errors.root.message}</Notice>}
      <fieldset className={group}>
        <legend className="mb-3 text-xl font-bold">Restaurant</legend>
        <Field label="Restaurant name" autoComplete="organization" error={errors.restaurantName?.message} {...register('restaurantName')} />
        <Field label="Cuisines" hint="Separate with commas" error={errors.cuisines?.message} {...register('cuisines')} />
        <Field label="Street address" autoComplete="street-address" error={errors.address?.line1?.message} {...register('address.line1')} />
        <Field label="City" autoComplete="address-level2" error={errors.address?.city?.message} {...register('address.city')} />
        <Choice label="State" error={errors.address?.stateCode?.message} {...register('address.stateCode')}>
          <option value="">Choose a state</option>
          {states.map(([value, name]) => <option key={value} value={value}>{name}</option>)}
        </Choice>
        <Field label="PIN code" inputMode="numeric" maxLength={6} autoComplete="postal-code" error={errors.address?.pinCode?.message} {...register('address.pinCode')} />
        <Field label="GSTIN (optional)" maxLength={15} error={errors.gstin?.message} {...register('gstin')} />
        <Field label="FSSAI licence (optional)" inputMode="numeric" maxLength={14} error={errors.fssaiLicence?.message} {...register('fssaiLicence')} />
      </fieldset>
      <fieldset className={group}>
        <legend className="mb-3 text-xl font-bold">Owner</legend>
        <Field label="Full name" autoComplete="name" error={errors.ownerName?.message} {...register('ownerName')} />
        <Field label="Email" type="email" hint="We send the link to set a password here." autoComplete="email" error={errors.ownerEmail?.message} {...register('ownerEmail')} />
        <Field label="Mobile number" type="tel" readOnly={!!ownerPhone} error={errors.ownerPhone?.message} {...register('ownerPhone')} />
      </fieldset>
      <fieldset className={group}>
        <legend className="mb-3 text-xl font-bold">Plan</legend>
        <Choice label="Plan" hint="You can change this later." error={errors.plan?.message} {...register('plan')}>
          <option value="BASIC">Basic</option><option value="PRO">Pro</option><option value="ELITE">Elite</option><option value="ELITE_PLUS">Elite Plus</option>
        </Choice>
        <Choice label="Billing" hint="Charged for each open branch, after the trial." error={errors.cycle?.message} {...register('cycle')}>
          <option value="MONTHLY">Monthly</option><option value="ANNUAL">Yearly</option>
        </Choice>
      </fieldset>
      <Button type="submit" busy={isSubmitting}>{label}</Button>
    </form>
  );
}
