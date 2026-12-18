# ingest-function-dataset

| id | kind | legend-pure / legend-engine | lite | why, decided by | evidence | owner |
|---|---|---|---|---|---|---|
| ingest-function-dataset | scope | an ingest dataset made by a Pure function is a materialized view, typed by its function | lite types a dataset made by a plain read of another store's table (`\|#>{db.table}#`): its columns are that table's; any other function is refused by name until materialized views land | the user, 2026-11-14 ("Upstream ingest yes": docs/DEPLOYMENT_DESIGN_2026_11_14.md §13, upstream's ingest words; §5, "What stays lite's": a function source may read stores, not only datasets); built under docs/DESK_DATA_ROADMAP_2026_10_29.md A1, any other function waiting on its stage F ("Later, on the user's word") | `model/IngestDefinition.java` `database` | roadmap stage F |
