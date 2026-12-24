# A runtime's JSON is read from the runtime

**What was wrong.** A `JsonModelConnection` gives a class's objects as JSON, and belongs to a runtime. Lite wrote it
into the mapping the runtime binds, as a made-up set of the class. Two runtimes may bind one mapping, and a mapping may
be included in another, so:
- a query of the class itself, asked under the second of two runtimes, read the first one's data;
- a model was refused whole ("Duplicated class mappings found with ID ...") where two runtimes bind a mapping and one
  that includes it, where an included mapping has a set of the class, and where another class's set takes the class's
  default id.

**What legend-engine does** (4.145.0, run on each shape): every such model compiles; each runtime reads its own data; a
set of the class in the mapping answers a query of the class, while the set that names the class as its source reads
the JSON. It refuses a query of a class no mapping maps. Lite answers one, as it did.

**What changed.** No set is made up. The reader takes the class's data from the runtime that asks. The step that wrote
the set, the JSON form of a relational set's source, `ClassMapping.Relational.sourceUrl` and a second rule about
duplicate ids are deleted: nothing else used them.

A JSON source's place column, its records' order, is left out of the statement where nothing reads it.

**Checked.** 37 queries over JSON connections, before and after: 27 the same, one wrong answer right, nine refusals
answered, none worse. The stress corpus has no two runtimes of one mapping with JSON, so no row moves.

**Seen beside it, open.**
- A to-many value in the JSON (`tags: String[*]`) is read as the list's text: a fetch answers `"tags":"[\"x\",\"y\"]"`,
  `size()` 1. legend-engine answers the list. The next change.
- An object nested in the JSON is read through (`$src.firm.name`), and is refused as a fetched child.

**Tests.** `JsonM2MIntegrationTest`: `eachRuntimeReadsItsOwnJson`, `aMappingAndOneThatIncludesItAreEachBound`,
`aSetOfTheSourceClassIsReadOnlyWhereItIsAskedFor`, `aTransformReadsThroughANestedObject`. `EngineMappingRulesTest`:
`aRuntimesJsonConnectionIsNoSetOfTheMapping`.
