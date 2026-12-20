import { useState } from 'react';
import { themeAttribute, themes, type Theme } from '~/lib/theme';

const names: Record<Theme, string> = { SYSTEM: 'Match device', LIGHT: 'Light', DARK: 'Dark' };

export function ThemeSelect({ initial }: { initial: Theme }) {
  const [theme, setTheme] = useState(initial);
  function choose(next: Theme) {
    setTheme(next);
    document.cookie = `theme=${next}; path=/; max-age=31536000; samesite=lax`;
    const value = themeAttribute(next);
    if (value) document.documentElement.dataset.theme = value;
    else delete document.documentElement.dataset.theme;
  }
  return (
    <label className="flex items-center gap-2 text-sm">
      Theme
      <select value={theme} onChange={(e) => choose(e.target.value as Theme)}
        className="min-h-12 rounded-control border border-line bg-surface px-3 text-base">
        {themes.map((t) => <option key={t} value={t}>{names[t]}</option>)}
      </select>
    </label>
  );
}
