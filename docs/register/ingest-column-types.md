# ingest-column-types

| id | kind | legend-pure / legend-engine | lite | why, decided by | evidence | owner |
|---|---|---|---|---|---|---|
| ingest-column-types | outcome | a written ingest column's type is a relation type's (`Int`, `Varchar(200)`, Pure types); how each lands in a table is the lakehouse's, unseen | lite's table type: the precise primitives as their relational types, `Boolean` a BIT, `StrictDate` and a bare `Date` a DATE, `DateTime` and `Timestamp` a TIMESTAMP, `String` an unbounded VARCHAR; a type naming no width (`Integer`, `Float`, `Number`) refused by name | invariant 4, 2026-10-29; confirmed by the user, 2026-12-18: "4 yes" (asked: "How an ingest column's type becomes a table column. Boolean becomes BIT, dates DATE, date-times TIMESTAMP, String unbounded text, and a type with no width is refused. The row that records this cites no decision of yours. Recommended: confirm it.") | `model/IngestDefinition.java` `columnType` | — |
