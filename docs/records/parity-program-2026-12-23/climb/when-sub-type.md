# whenSubType

**What was missing.** `x|$x->whenSubType(@Car).doors`, in a column, a filter, a grouping key, or over a to-many
(`$g.vehicles->whenSubType(@Car).doors`), was refused everywhere `subType(@Car)` is answered; 20 of the parity program's
function services ask for one.

**What changed.** The resolver reads `whenSubType` wherever it reads `subType` (`NativeFn.SubtypeForm.isDowncast`): the
subtype's own columns, absent on an object of another type. That is what Pure's `whenSubType` says (the source where it is
an instance of the type, else nothing), and what legend-engine does: its router and its SQL generation name the two
functions side by side.

**The same as legend-engine.** 20 forms, each with `whenSubType` and with `subType`, on legend-engine 4.145.0's own runner:
it answers the same rows for both in every form. Lite answers 12 of the 20, the same rows, and refuses 8 with both
functions alike.

**Not here.** What `subType` does not answer either: the downcast object as a value (`$x->whenSubType(@Car)->isEmpty()`),
the downcast of a whole extent (`Vehicle.all()->whenSubType(@Car)`), a downcast inside a `map` over a to-many, and a
subtype's property read through a downcast to another leaf. Lineage (`lineage.ScanRelations`) names `subType` alone.

**Tests.** `WhenSubTypeIntegrationTest`, each query with both functions.
