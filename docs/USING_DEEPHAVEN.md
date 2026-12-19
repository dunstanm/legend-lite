# Using your own Deephaven server with legend-lite

> **WARNING: DEEPHAVEN IS NOT APACHE 2.0.** Legend-lite is under Apache 2.0. The Deephaven server you run is under
> the Deephaven Community License. As lite reads that licence's section 4, a firm may run the server for its own use,
> but may not let a third party define the schemas of the server's tables. When you deploy to your server, lite's
> loader makes tables on it as your deployment's model defines them, and each of them is an input table
> (`docs/DEEPHAVEN_PLAN_2026_10_22.md` DH15). **Deploy only models your own firm defines, or get a commercial licence
> from Deephaven first.** Lite checks none of this. Read the licence itself, which comes with the server: this page is
> lite's reading of it, not legal advice.
>
> The same warning is at the top of lite's loader (`core/src/main/deephaven/legend-loader.groovy`), is printed by
> every install, and is written in your server's log each time the loader makes tables (phase 4's design,
> `docs/designs/2026-12-18-deephaven-landing-phase-4.md`, its question 1: the user, 2026-12-19).

## What you bring, and what lite brings

- **You bring** a Deephaven server you run, signed in to with a pre-shared key, and a Deephaven licence that covers
  how you use it. Lite is tested on Deephaven 43.1.
- **Lite brings** no Deephaven code. Lite's build holds no Deephaven package: lite sends the server's requests with its
  own client (`docs/DEEPHAVEN_PLAN_2026_10_22.md` DH11). The page loads Deephaven's JS library, for live grids, from
  your own server (`/jsapi/dh-core.js`) when it runs, never from lite. A server that serves none is refused by name.

## What lite does on your server

- **Reads.** A query planned by lite runs on your server as a Deephaven request. Its rows come back to the page, and
  a grid's view is followed live while it is shown.
- **Loads.** Lite's loader makes a deployment's tables, from their Kafka topics or delivered files, and checks each
  one against the deployment's plan before it publishes it. A table that is not as declared fails the server's start,
  naming it. Lite loads only a deployment's own tables, never a query's rows.
- **Input tables.** Every table lite makes on Deephaven is an input table. Nothing in lite writes rows into one, and
  you never declare one yourself.

## Installing a deployment

1. Plan the deployment for your server: the planner's `deephaven` request, op `plan`, answers the deployment's plan.
   The plan is data, never code.
2. Install it: the install (`datacube/demo/deephaven/install.ts`) writes the plan (`plan.json`), lite's loader and
   the application file (`legend.app`) into one folder, and prints the licence's warning.
3. Start your server with that folder as its application folder (`-Ddeephaven.application.dir=<folder>`), its Groovy
   console (`-Ddeephaven.console.type=groovy`), and `LEGEND_DEEPHAVEN_PLAN` set to the plan's path in its
   environment. At start the loader makes the tables and writes the warning in the server's log.
