import { z } from 'zod';

/** Accepts 98765 43210, 098765 43210 or +91 98765 43210; gives +919876543210. */
export const indianMobile = z.string().transform((value, ctx) => {
  const digits = value.replace(/[\s-]/g, '').replace(/^(\+91|91(?=\d{10}$)|0)/, '');
  if (!/^[6-9]\d{9}$/.test(digits)) {
    ctx.addIssue({ code: 'custom', message: 'Enter a 10-digit Indian mobile number' });
    return z.NEVER;
  }
  return `+91${digits}`;
});

export const email = z.string().trim().toLowerCase().pipe(z.email('Enter a valid email address'));
export const code = z.string().trim().regex(/^\d{6}$/, 'Enter the 6-digit code');
// Length beats symbols. The server also rejects common and leaked passwords.
export const newPassword = z.string().min(10, 'Use at least 10 characters').max(128, 'Use at most 128 characters');

const optional = <T extends z.ZodType>(schema: T) => z.literal('').transform(() => undefined).or(schema);

export const registration = z.object({
  restaurantName: z.string().trim().min(2, 'Enter the restaurant’s name').max(120),
  ownerName: z.string().trim().min(2, 'Enter the owner’s name').max(120),
  ownerEmail: email,
  ownerPhone: indianMobile,
  address: z.object({
    line1: z.string().trim().min(3, 'Enter the street address'),
    city: z.string().trim().min(2, 'Enter the city'),
    stateCode: z.string().regex(/^\d{2}$/, 'Choose the state'),
    pinCode: z.string().trim().regex(/^[1-9]\d{5}$/, 'Enter a 6-digit PIN code'),
  }),
  cuisines: z.string().transform((v) => v.split(',').map((c) => c.trim()).filter(Boolean)).pipe(z.array(z.string()).min(1, 'Enter at least one cuisine')),
  gstin: optional(z.string().trim().toUpperCase().regex(/^\d{2}[A-Z]{5}\d{4}[A-Z][1-9A-Z]Z[0-9A-Z]$/, 'Enter a valid 15-character GSTIN')),
  fssaiLicence: optional(z.string().trim().regex(/^\d{14}$/, 'Enter the 14-digit FSSAI number')),
  plan: z.enum(['BASIC', 'PRO', 'ELITE', 'ELITE_PLUS']),
  cycle: z.enum(['MONTHLY', 'ANNUAL']),
}).refine((r) => !r.gstin || r.gstin.startsWith(r.address.stateCode), {
  path: ['gstin'], message: 'The first two digits must match the state',
});

/** GST state codes. */
export const states: [string, string][] = [
  ['35', 'Andaman and Nicobar Islands'], ['37', 'Andhra Pradesh'], ['12', 'Arunachal Pradesh'], ['18', 'Assam'], ['10', 'Bihar'], ['04', 'Chandigarh'],
  ['22', 'Chhattisgarh'], ['26', 'Dadra and Nagar Haveli and Daman and Diu'], ['07', 'Delhi'], ['30', 'Goa'], ['24', 'Gujarat'], ['06', 'Haryana'],
  ['02', 'Himachal Pradesh'], ['01', 'Jammu and Kashmir'], ['20', 'Jharkhand'], ['29', 'Karnataka'], ['32', 'Kerala'], ['38', 'Ladakh'], ['31', 'Lakshadweep'],
  ['23', 'Madhya Pradesh'], ['27', 'Maharashtra'], ['14', 'Manipur'], ['17', 'Meghalaya'], ['15', 'Mizoram'], ['13', 'Nagaland'], ['21', 'Odisha'],
  ['34', 'Puducherry'], ['03', 'Punjab'], ['08', 'Rajasthan'], ['11', 'Sikkim'], ['33', 'Tamil Nadu'], ['36', 'Telangana'], ['16', 'Tripura'],
  ['09', 'Uttar Pradesh'], ['05', 'Uttarakhand'], ['19', 'West Bengal'],
];

const pin = z.string().trim().regex(/^[1-9]\d{5}$/, 'Enter a 6-digit PIN code');

/** A place a customer keeps for delivery orders. */
export const savedAddress = z.object({
  label: z.string().trim().max(40, 'Use at most 40 characters').optional().transform((v) => v || undefined),
  line1: z.string().trim().min(3, 'Enter the house and street').max(200),
  line2: z.string().trim().max(200).optional().transform((v) => v || undefined),
  city: z.string().trim().min(2, 'Enter the city').max(80),
  stateCode: z.string().regex(/^\d{2}$/, 'Choose the state'),
  pinCode: pin,
});

/** Where this delivery goes, and who takes it at the door. */
export const deliveryTo = z.object({
  name: z.string().trim().min(2, 'Enter the name for the door').max(80),
  phone: indianMobile,
  line1: z.string().trim().min(3, 'Enter the house and street').max(200),
  line2: z.string().trim().max(200).optional().transform((v) => v || undefined),
  landmark: z.string().trim().max(120).optional().transform((v) => v || undefined),
  city: z.string().trim().min(2, 'Enter the city').max(80),
  pinCode: pin,
});
