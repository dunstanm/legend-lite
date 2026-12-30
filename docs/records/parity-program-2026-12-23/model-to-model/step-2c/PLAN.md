# Step 2c: a JSON column under a class mapped in Pure (designed, not started; 2026-12-27)

A table's column holds a document, read through a `Binding` (`doc: Binding s::Json : [t::DB]D.DOC`); a class mapped in Pure over that table's
class reads `$src.doc.firm.name`, `$src.doc.orders`. The design below was worked out from the code of #727. No code is written.

## Done when

- **80 of the 94 column questions** are right (`mkcol.py` makes them from `features.q`; `judge.py` compares them with the document's answers).
  44 are right today, 3 are wrong (`{"nm":null}` for an object that is not there: `one/g1`, `byid/g1`, `handed/g1`), 33 are refused and are to
  gain. The other 14: 8 are refused over tables and documents too, and 6 do not fit a column (`same`, `xstore`, `unlined`).
- `col.q`'s 21 are right (`colwant.py`; today 12 right, 7 refused, `joined_g` and `up_g` wrong).
- Nothing `main` answers right is lost; no SQL size rises (plain table queries must keep their SQL).

These are its tests: no further kinds. They go into a new last file of the worked answers, `json-column.txt`, with floors for H2 and SQLite.

## The design

1. **The id of a column's documents:** `json\0<mapping>\u0004<set id>` in the place of `json\0<mapping>` (`JsonSourceFrame.Holder` parses ids from
   the end, so all it does today stands); `mappingOf` cuts at `\u0004`; a new `setOf(id)`: not null means "of a column", at any depth.
   (Join characters at run time: a constant that holds `\u0001` or `\u0002` breaks the browser build; `\u0003` and `\u0004` do not.)
   `ClassSources.document`, for a holder whose own set id is such an id: the table's rows (`get(mapping, holder class, set, context)`, without their
   top steps), keyed by the table's primary key, `DATA` = the column's JSON (`DocumentInstance.document` of the binding), kept where it is an
   object (`isKind(DATA, 'map') == true`), then `source(...)` as for a document.
2. **The step to it.** At the end of `ClassSources.build`'s relational arm, after the `stcNavTransplants` loop and as that does (the row type stays): one
   `TypedNavigate(…PRE_MAP…)` for each document property, only where the document reads the row's own columns and the set has a primary key; and the
   bindings become a `RowReads` with a record: no path gives null, `[doc]` the step's slot, `[doc, rest…]` the value in place from the column's JSON.
   A step nobody asks for is stripped. `plainRoot` and `withRootFrame` must look through these steps; look at how `StackBuilder` lifts the
   steps of a union's sets. If plain table queries move: the same step only in the context of a rewritten query. Set aside: a special id for the table's own
   extent (a joined table's document would be missed); the prototype `400b01c24d` (4 files, 81 lines) put the step in the binding's place always.
3. **`ofADocument(rows)`:** a document's root, or a row type with a column that starts `u_frame_of_`. `keys` and `places` follow: a list has places, the
   table's rows have none. A sum of nothing in a column's document is 0, a joined text `''`. `RelationalRootForm.primaryKeyColumns` asks the frame's
   `keys` first.
4. **`SourceRows.One.behind(p)`:** rows that have `$held:p` give the step's rows before the embedded arm (the embedded instance leaves lists out).
5. **`SourceQueries.asHeld` for a table's extent** (a mapping's lines only): find the first step whose rows have a document, by walking `SourceRows` along
   the path. `doc` itself becomes `<from>.$held:doc`; further objects stay steps; one plain value keeps the program's own path, so `main`'s SQL; a plain
   list, or a value through a list, is read in place, `X.$held:<path from the document>`. A joined table's list of plain values stays refused.
6. **`toOne()` on the way:** of a single object it changes nothing, as over tables and as `main` reads (one step, not two); of a list the second step, which raises
   for none and for several, stays.
7. **One rule for a column's single object, for both readers:** nothing is asked of it, as `main` reads (`D.DOC -> 'firm' ->> 'name'`): a row where it is an
   object, else none, for a required one too; in place, `get` inside `get`, and whole objects cast by `to(@C)`, not by `PURE_CAST`. Not #727's `ofOne`: it would
   grow every read `main` answers. Seen by `wrapcol.py` (each single object written as a list of one): 11 answers are nothing where a document
   gives the object; tables, filters, lines and fetches must all give that. Check that dates and lists read the same both ways.
8. **Still refused, by name:** a table with no primary key; `Firm.all().doc.orders` straight over the table's class; a column that is itself a list; a
   document read through a join (its single values answer as today); a document class with lists only; a computed line over an object behind a step.

About 90 to 120 lines. Beside its own questions run the 36 stress services `SJ_` and `SD_`, legend-engine's semi-structured tests, and the size pins.
