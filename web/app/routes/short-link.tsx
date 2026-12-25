import { redirect } from 'react-router';
import type { Route } from './+types/short-link';

/** The short form of a restaurant's address, for printed codes and messages. */
export function loader({ params }: Route.LoaderArgs) {
  return redirect(`/restaurant/${encodeURIComponent(params.slug)}`, 301);
}
