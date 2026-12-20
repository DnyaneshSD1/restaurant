import { useEffect, useState } from 'react';

/**
 * Reads the single-use token after the # of an emailed link, then clears the address bar.
 * Browsers never send that part to a server, so it cannot end up in an access log.
 */
export function useLinkToken(): string | null | undefined {
  const [token, setToken] = useState<string | null>();
  useEffect(() => {
    setToken((now) => now ?? (window.location.hash.slice(1) || null));
    window.history.replaceState(window.history.state, '', window.location.pathname);
  }, []);
  return token;
}
