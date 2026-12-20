export const themes = ['SYSTEM', 'LIGHT', 'DARK'] as const;
export type Theme = (typeof themes)[number];

export function readTheme(cookie: string | null): Theme {
  const value = cookie?.match(/(?:^|;\s*)theme=(\w+)/)?.[1];
  return themes.find((t) => t === value) ?? 'SYSTEM';
}

/** undefined lets the system setting decide. */
export const themeAttribute = (t: Theme) => (t === 'SYSTEM' ? undefined : t === 'DARK' ? 'dark' : 'light');
