// THE SWAPS DESK, AN EXAMPLE OF DATACUBE'S (live-desk.ts): a desk that deals interest-rate swaps, on the one trading model
// and the pricing library -- its project a version the site releases, its systems simulated in the tab (live-swaps.ts).
//
// ITS PAGE IS A SAVED PAGE, a file among the project's (swaps-desk.page.json) that no code here writes. To change it, open
// the desk in DataCube, change it there, and keep what File ▸ Export Page File… writes in the file's place.

import { readPage } from '../../src/page-document.ts';
import type { LiveDesk } from '../live-desk.ts';
import { SWAPS_DEPLOYMENT, SWAPS_ID, SWAPS_IN_TAB, SWAPS_PROJECT, SWAPS_SPACE } from './model.ts';

export const SWAPS_DESK: LiveDesk = {
  id: SWAPS_ID,
  project: SWAPS_PROJECT,
  space: SWAPS_SPACE,
  words: {
    [SWAPS_IN_TAB.name]: {
      label: 'Swaps desk: a book of 1,000 swaps, priced live in this tab',
      about: 'A rates desk\'s day: its interest-rate swaps in dollars, euros and sterling, each priced from its own terms by lite\'s '
        + 'pricing library as the market moves -- what the book is worth and what it made since the open, the rates the desk quotes, '
        + 'its clients, and two years of its curves. DuckDB in this tab computes every figure; the market and the trades are simulated.',
    },
  },
  on: [SWAPS_IN_TAB.runtime, SWAPS_DEPLOYMENT],
  start: async (tab) => (await import('./local-host.ts')).startSwaps(tab),
  page: async () => {
    const file = await fetch('releases/swaps-desk/swaps-desk.page.json');
    if (!file.ok) throw new Error(`the swaps desk's page was not read: ${file.url} answered ${file.status}`);
    return readPage(await file.text());
  },
};
