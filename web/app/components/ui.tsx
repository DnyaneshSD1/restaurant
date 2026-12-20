import type { ButtonHTMLAttributes } from 'react';

const looks = {
  primary: 'bg-accent text-on-accent',
  secondary: 'border border-line bg-surface text-ink',
  danger: 'bg-danger text-on-danger',
};

export function Button({ look = 'primary', className = '', ...props }: ButtonHTMLAttributes<HTMLButtonElement> & { look?: keyof typeof looks }) {
  return (
    <button type="button" {...props}
      className={`min-h-12 rounded-control px-5 font-semibold transition-opacity hover:opacity-90 disabled:opacity-50 ${looks[look]} ${className}`} />
  );
}
