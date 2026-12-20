import type { Config } from '@react-router/dev/config';

// Public pages are rendered on the server (decision 7). Signed-in areas
// will export clientLoader only, so they stay client-rendered.
export default { ssr: true } satisfies Config;
