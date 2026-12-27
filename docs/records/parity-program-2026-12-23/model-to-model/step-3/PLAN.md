# Step 3: a checked fetch says where each object came from (notes, 2026-12-27; no code is written)

`questions.py` writes the 26 questions, `answers.txt` holds what legend-engine 4.145.0 gave. **Agreed:** the user, 2026-12-27, to the 15 recorded answers over
tables that gain their `source`: "Agreed on step 3". The simplest shape of the code is the last section; it replaces points 1, 3 and 4 of "place by place".

**Done when:** 80 of legend-engine's 231 (44 after 2b; 39 more lack only this record).

## What legend-engine writes
`{"defects":[...],"source":{<the checked object it was made from>},"value":{...}}`, layer under layer, the innermost
`"source":{"number":<record's place, from 1>,"record":"<the record's own text>"}`.
- a source's `value` holds what the lines read of it, what the rules read of it, and what its own class's constraints read
- a source's `defects` are its own class's constraints (a mapped layer's too), with paths into its lists
- over tables: ASKED already (probe-bothchecked, legend-engine 4.145.0): `"source":{"defects":[],"value":{"k":1}}`, the source's
  checked object with no inner `source`, a table's row having no record. So ONE rule: every layer is written, the record only from JSON.
  A union of Pure sets: one tree for all its sets, a property only the other set reads is null there

## Where it goes in the code as it is on 2b
- `SourceTrees.serialize`: for a checked fetch of `Mapped` objects the tree gets one node more, under a key no class writes:
  an own object (`x|x`), its children what is read of the source. `again` carries it through the next layer: there its
  children go through `node(...)`, and its rules are the constraints of ITS class (`CheckedObject.root()`), not null.
- the layer that ends at a document adds the record's own node: `number` = the place + 1, `record` = the cell's text.
- `GraphEmission`: an own object's child over the same row exists already (`ofTheRow`).
- `Lowerer.serializeGraph` / `CheckedEnvelope.wrap`: the node goes beside `defects` and `value`, not into `value`.

## The other parts of the step
- four tests: a rule that reads a required property the mapping leaves out is reported as a defect, not refused
- the checked fetches of the object itself that FOLLOW-UPS lists
- not solved, stay out: a record that cannot be read (2), rules switched off by an option (2), a rule on a child through
  an association (2)

The tests, one by one: `../legend-engine-tests.tsv`.

## Is there another judge?
Pure itself: `graphFetchChecked` is legend-engine's own function (a NotImplementedFunction in core/pure/graphFetch/graphFetch.pure:32,38, run only by its plan), so legend-engine is the
only answer there is; `Checked<T>` (core/pure/dataQuality/dataQuality.pure:39) says what `source` is.

## What a source's `value` holds: read in legend-engine's code
graphExtension.pure:396-500 (`calculateSourceTree`), :772-797 (`enrichSourceTreeNode`), modelToModel.pure:295-312:
1. the target's tree first gets what the target's own rules read (only rules whose required properties are mapped);
2. for each property of that tree: every path its line reads of `$src`; a nested object's set puts its own paths at the end of the path that leads to it;
3. what the set's `~filter` reads, where the node is of the set's source class;
4. what the source class's own rules read (every level below too); the query's own filter adds nothing (its paths are the target's);
5. an explosion: the paths of every line of the set;
6. `sortTree()`: by the properties' names. A union: the first set's tree, the others' as subtype trees (asked: one tree, null for what a set does not read).
A property given the source's object as it is (no set): the target's tree below it.

## Recorded answers that move: counted
15 over tables, all in worked-answers files of this program: mapped-features (T checked_fetch, T checkedchild_fetch), mapped-fetched (K l1-l5; O checked_with_no_rules,
a_rule_below_an_object_of_the_row, a_rule_below_what_only_a_rule_reads; P a_rule_at_its_object_s_date), mapped-links (EV checked_at_a_date), mapped-unions (U checked, U checked_own,
R nav_checked). 2 from JSON (mapped-features J checked_fetch, J checkedchild_fetch). None else: the stress services of checks and the mapping tests go through tables only, no source there
(as legend-engine); MergeOperationIntegrationTest and GraphFetchCheckedIntegrationTest read `defects` and `value` only.

## Asked: 26 basic checked fetches, 13 from JSON (J) and the same 13 over tables through a chain (T): `answers.txt`
- J and T answer alike in every one of the 13 but for the innermost `"source":{"number":n,"record":"..."}`, which only J has. So ONE rule for every kind of source.
- `narrow` {id}; `rule` (a target's rule reads v) {first,id}; `srcrule` {id,age} with the source's defect; `setfilter` {id,last}; `child` {id,orders:[{item}]};
  `childrule` defects `few@os[0]`, and in the source `less@orders[0]`; `path` {firm:{name},id}, `firm: null` where there is none; `nolinedown` as if the line were written;
  `computed` {first,id,last}: what the computed property reads, not itself; `itself` {first,id}; `layers`: the middle object with its own defects, then its own source.
- the names are in alphabetical order; what a rule adds comes after (`{"id":1,"age":30}`).
- legend-engine's own faults, not followed: `computedT` v is null over tables (a computed property read through a chain); `queryfilterT` {id} where `queryfilterJ` has {first,id}: from
  JSON the query's own filter adds what it reads, over a chain it does not. Lite: one rule for both, (DECIDE when building: see what filterOnAssociationChecked's golden holds).

## The code, place by place
1. The typed tree: `TypedGraphFetch` (checked) gets one more part, `made`: `CheckedSource(classFqn, tree, rules, made, record)`: the checked object of what each object was made from, over the same
   object; recursive, one a layer; `record`: whether it is a document's record. No special property names (the trial 9df492a0b3 used keys with a NUL in them: not that).
2. `SourceTrees.serialize`, checked, `of` a `Mapped m`: after `tree(...)`:
   - `reads` = what the written nodes and rules read of the object (`ConstraintReads.read` of the trial, 9 lines), + what `m.set()`'s own filter reads (`PureSet.extent`), + from a document what the
     query's own filter reads (legend-engine does so there only), + what the source class's own rules read (`CheckedObject.root().checks(from, ...)`);
   - the innermost `made` of the fetch gets a new one inside, its tree `reads` as nodes by their names, in alphabetical order, what the rules add after them; its rules null (not written yet).
   A fetch that already has a `made` (an earlier layer's): its tree and rules are written over the new source first: `tree(made.tree, of.seen(v), CheckedObject.root(), null)`, as a root object's.
3. The last layer, a `Plain` object read from its store: `made` is written as any checked object of the class is (`GraphEmission.checking(CheckedObject.root()).buildGraphNode0(...)` over the same row,
   own rules), and of a document's record the two leaves `number` = `$row:u_frame_ord__` + 1 and `record` = `$row:data` as text (RowReads already reads a column by that name).
4. `TypedSerializeGraph` gets the node `source` (null for none) beside `checkedConstraints`; `Lowerer.objects`: the source's object with its OWN list of hoisted defects; `CheckedEnvelope.wrap` writes
   `{"defects","source","value"}`.
5. `GraphEmission.ofTheRow`'s refusal "an object of its owner's own row, with constraints to check": may go with it, the same own list of hoists (check: worked answers O a_rule_of_an_object_of_the_row).
6. The old code that goes: `SourceTrees` ~69 (`NotHere`: a checked fetch of a class in tables that leads to a set mapped in Pure) and `!fromPure` in `SourceQueries.extent`.
7. A union: `ListsTogether` writes each member with a tree of its own; legend-engine writes ONE tree for all, null for what a set does not read (asked, `some`). Do it only if it is small, else the list.
Tests: a new worked-answers file `mapped-checked.txt` from the 26 (J and T) + the 17 that move; floors.

## A simpler shape for point 1: a node says WHERE it is written
- `TypedGraphTree.defectsOnly` (and `TypedSerializeGraph.Child.defectsOnly`) is a yes/no for "only its defects, not its value". It becomes one of three: in the value (as now), its defects only (as now), or beside the
  value as the object's SOURCE. No new part of `TypedGraphFetch`, no special property names (the prototype's `\0source`), one list of nodes as now, and every reader of the flag is a place to look at (the compiler finds them).
- A source node is an own object (`x|x`) like any other; `rules` null = written as it is (the record: `number`, `record`), `rules` a list, empty too = the checked envelope with its own defects, value and source inside.
- `SourceTrees.again` carries it to the next layer as it does any own object; there its rules are its class's (`CheckedObject.root()`), and the new, innermost source goes under it.
- `Lowerer`: children written as SOURCE are gathered apart, each with its own hoists, and handed to `CheckedEnvelope.wrap`.
- `StoreResolver.ofTheRow` / `GraphEmission` ~281, ~400: own objects over the same row are demanded already.
- the reads of the source: the prototype's `read(nodes, rules, of)` (25 lines) and `asked(reads, class)` (15 lines), sorted by name; `ConstraintReads.read` (9 lines).
