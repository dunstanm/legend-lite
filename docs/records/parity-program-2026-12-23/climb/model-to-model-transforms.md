# Model-to-model transforms that compose (19 tests)

**What the rows named.** 16 tests whose services stand in a file lite left out (`94-gap-services.pure`): their mappings
(`8115-m2m-gaps.pure`, `75-surface-gaps.pure`) give a property through an enumeration mapping, hand an object on with
no set named, or name a local property as the class names one of its own. And 8 of the transforms `CLIMB.md`'s second
entry left refused: a call of a function or of a derived property of the source (4), and a `map` over a value of the
source (4).

**What changed.** An enumeration mapping, a `map` over one value, a function and a derived property are transforms like
any other: read in place wherever the property is, through a chain and behind a navigation. A value the enumeration
mapping does not list raises, as Pure's `toDomainValue` does. The three files load.

**Still refused, by name:** a `map` or a call that works on a list of the source (`$src.names->map(n|$n->toUpper())`,
`$src.name->map(n|$src.names)`, `$src.allNames()`). The join that reads the list has multiplied the rows before the
transform sees them, so read in place it is worked out once for each value.

**How the rows moved.** 19 of the 24 are `same`: the 8, and 11 of the 16. The other 5 are refused, each now named by its
own cause: an object handed on with no set of its class (`MX_TradeLinkDesk`, `MX_TradeLinkTier`, `MX_TradeLinkTree`),
and a local property the class has too (`MX_LocalProperty`, `MX_LocalPropertyTree`).

**Tests.** `ModelToModelEnumerationTest`, `M2MRefusedTransformTest`, `RefusalFeatureTest`.
