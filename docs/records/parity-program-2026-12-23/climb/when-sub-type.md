# whenSubType

**What was missing.** `x|$x->whenSubType(@Car).doors`, in a column, a filter, a grouping key, or over a to-many
(`$g.vehicles->whenSubType(@Car).doors`), was refused everywhere `subType(@Car)` is answered; 20 of the parity program's
function services ask for one.

**What changed.** Where an object's row says its type, the resolver reads `whenSubType` wherever it reads `subType`
(`NativeFn.SubtypeForm.isDowncast`): the subtype's own columns, absent on an object of another type. A row says its
type where a union or inheritance operation maps the class (each row is of one of its sets), and where a property's
line names the subclass's own set. That is what Pure's `whenSubType` says: the source where it is an instance of the
type, else nothing.

**Refused by name.** `whenSubType(@Sub)` where `Sub` is mapped over the very rows a superclass's plain set reads (one
table, the subclass's set a `~filter` of its own or none), with no operation between them: nothing there says which rows
are a `Sub`. legend-engine reads the subclass's columns on every such row, for `whenSubType` as for `subType`
(`[1, 2], [2, 99]` where row 2 is no `Sub`); Pure's `whenSubType` does not, so answering either way is the owner's to
rule, and until then it is refused (`u9-polymorphic-query-subtype-over-inheritance`). `subType`, a cast, reads those
columns there as before, as legend-engine does.

**The same as legend-engine.** 21 forms over an inheritance operation, each with `whenSubType` and with `subType`, on
legend-engine 4.145.0's own runner: it answers the same rows for both in every form. Lite answers 13 of the 21, the same
rows, and refuses 8 with both functions alike.

**Not here.** What `subType` does not answer either: the downcast object as a value (`$x->whenSubType(@Car)->isEmpty()`),
the downcast of a whole extent (`Vehicle.all()->whenSubType(@Car)`), a downcast inside a `map` over a to-many, and a
subtype's property read through a downcast to another leaf. Lineage (`lineage.ScanRelations`) names `subType` alone.

**Tests.** `WhenSubTypeIntegrationTest`: each answered query with both functions, and the refusal.
