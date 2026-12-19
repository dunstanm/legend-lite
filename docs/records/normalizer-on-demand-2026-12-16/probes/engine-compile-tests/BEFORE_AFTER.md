# Before and after PR #372: every answer that moves, from a run

**Run 2026-12-19.** Each of legend-engine's 340 compile cases (this folder's `RESULTS.md`) and 35 models written
for the rules about a mapping's sets went through two builds of lite: `main` at `f868e9387d` and PR #372's head.
Each model was asked three ways: lite's Studio compile route as text, the same route as the PMCD JSON legend-engine
wrote (the 338 cases that have one), and the model's own build (`Compiler.compileModel`). The 35 models also went
through legend-engine 4.145.0 itself. The harness is `harness/LiteDiff.java.txt`.

- **1088 answers** on each build, of 375 models; **96 differ**, of 39 models.
- **74 change the verdict**, every one from "compiles" to "refused"; **0 go from refused to compiles**.
- The other 22 are refused on both builds and change their sentence to legend-engine's.

## The 35 models (the text route; the model's own build agrees on every row)

The base models are `EngineMappingRulesTest`'s constants; a relational set "that names no database" is
legend-pure's older shape, which lite's reader skips and legend-engine refuses however it is starred.

| Model | legend-engine | `main` | PR #372 |
|---|---|---|---|
| `ROOTS`: two Pure sets of a class, one starred | compiles | compiles | compiles |
| `ROOTS`, neither starred | refused: "Class 'test::A' is mapped by 2 set implementations and has 0 roots. There..." | compiles | **refused: "Class 'test::A' is mapped by 2 set implementations and has 0 roots. There..."** |
| `ROOTS`, both starred | refused: "Class 'test::A' is mapped by 2 set implementations and has 2 roots. There..." | refused: "MappingDefinition 'test::M3' contains multiple ClassMappings for class 'te..." | **refused: "Class 'test::A' is mapped by 2 set implementations and has 2 roots. There..."** |
| `ROOTS`, an included mapping's sole set unstarred | compiles | compiles | compiles |
| `MERGE`: two relational sets and the starred merge Operation | compiles | compiles | compiles |
| `MERGE`, the merge Operation unstarred | refused: "Class 'surface::MergeTgt' is mapped by 3 set implementations and has 0 roo..." | compiles | **refused: "Class 'surface::MergeTgt' is mapped by 3 set implementations and has 0 roo..."** |
| `MERGE`, the two relational sets starred, the merge Operation not | refused: "Class 'surface::MergeTgt' is mapped by 3 set implementations and has 2 roo..." | refused: "MappingDefinition 'surface::LastSurface' contains multiple ClassMappings f..." | **refused: "Class 'surface::MergeTgt' is mapped by 3 set implementations and has 2 roo..."** |
| `MERGE`, one relational set starred beside the starred merge Operation | refused: "Class 'surface::MergeTgt' is mapped by 3 set implementations and has 2 roo..." | compiles | **refused: "Class 'surface::MergeTgt' is mapped by 3 set implementations and has 2 roo..."** |
| a relational set of a class beside its starred ServiceStore set | compiles | compiles | compiles |
| the same, both starred | refused: "Class 'p::Firm' is mapped by 2 set implementations and has 2 roots. There..." | compiles | **refused: "Class 'p::Firm' is mapped by 2 set implementations and has 2 roots. There..."** |
| the same, neither starred | refused: "Class 'p::Firm' is mapped by 2 set implementations and has 0 roots. There..." | compiles | **refused: "Class 'p::Firm' is mapped by 2 set implementations and has 0 roots. There..."** |
| the same, the relational set starred | compiles | compiles | compiles |
| a starred relational set that names no database, beside a Pure set | refused: "Can't resolve from 'null' path" | compiles | compiles |
| the same, neither starred | refused: "Can't resolve from 'null' path" | compiles | **refused: "Class 'model::Person' is mapped by 2 set implementations and has 0 roots...."** |
| the same, both starred | refused: "Can't resolve from 'null' path" | compiles | **refused: "Class 'model::Person' is mapped by 2 set implementations and has 2 roots...."** |
| the same, the Pure set starred | refused: "Can't resolve from 'null' path" | compiles | compiles |
| a class's one set, a ServiceStore set, unstarred | compiles | compiles | compiles |
| a relational set and another class's ServiceStore set with one id | refused: "Duplicated class mappings found with ID 'per' in mapping 'p::M'" | compiles | **refused: "Duplicated class mappings found with ID 'per' in mapping 'p::M'"** |
| two relational sets of two classes with one id | refused: "Duplicated class mappings found with ID 'per' in mapping 'p::M'" | refused: "MappingDefinition 'p::M': set id 'per' is used by class mappings of both '..." | refused: "MappingDefinition 'p::M': set id 'per' is used by class mappings of both '..." |
| a relational set and a ServiceStore set of one class with one id | refused: "Duplicated class mappings found with ID 'firm' in mapping 'p::M'" | compiles | **refused: "Duplicated class mappings found with ID 'firm' in mapping 'p::M'"** |
| `MERGE`, the merge Operation given a relational set's id | refused: "class org.finos.legend.pure.generated.Root_meta_relational_mapping_RootRel..." | compiles | **refused: "Duplicated class mappings found with ID 'mgA' in mapping 'surface::LastSur..."** |
| a relational set whose id an included mapping's ServiceStore set has | refused: "Duplicated class mappings found with ID 'per' in mapping 'p::M'" | compiles | **refused: "Duplicated class mappings found with ID 'per' in mapping 'p::M'"** |
| an XStore line naming a relational set and a ServiceStore set | compiles | compiles | compiles |
| the same, one id unknown | refused: "Can't find class mapping 'nope' in mapping 'p::M'" | compiles | **refused: "Can't find class mapping 'nope' in mapping 'p::M'"** |
| `XSTORE`: the engine test's model | compiles | compiles | compiles |
| `XSTORE`, one id unknown | refused: "Can't find class mapping 'p1' in mapping 'test::crossPropertyMappingWithLo..." | compiles | **refused: "Can't find class mapping 'p1' in mapping 'test::crossPropertyMappingWithLo..."** |
| `ENUMERATION_IDS`: distinct ids across includes | compiles | compiles | compiles |
| `ENUMERATION_IDS`, a mapping's own two with the default id | refused: "Duplicated enumeration mappings found with ID 'test_B' in mapping 'test::M..." | compiles | **refused: "Duplicated enumeration mappings found with ID 'test_B' in mapping 'test::M..."** |
| `ENUMERATION_IDS`, an id an included mapping has | refused: "Duplicated enumeration mappings found with ID '2' in mapping 'test::M3'" | compiles | **refused: "Duplicated enumeration mappings found with ID '2' in mapping 'test::M3'"** |
| an M2M property through an included mapping's enumeration mapping | compiles | compiles | compiles |
| the same, the include removed | refused: "Can't find enumeration mapping 'model_IncType2'" | compiles | **refused: "Can't find enumeration mapping 'model_IncType2'"** |
| `SOURCE_VALUES`: text source values | compiles | compiles | compiles |
| `SOURCE_VALUES`, a text and a whole number | refused: "Only one type of source value (integer, string or an enum) is allowed for..." | compiles | **refused: "Only one type of source value (integer, string or an enum) is allowed for..."** |
| `SOURCE_VALUES`, another enumeration's value and a text | refused: "Only one type of source value (integer, string or an enum) is allowed for..." | compiles | **refused: "Only one type of source value (integer, string or an enum) is allowed for..."** |
| `SOURCE_VALUES`, a whole number and another enumeration's value | refused: "Only one type of source value (integer, string or an enum) is allowed for..." | compiles | **refused: "Only one type of source value (integer, string or an enum) is allowed for..."** |

What the table shows beside the moves:

- Two relational sets of two classes with one id are refused on both builds in lite's own sentence, where
  legend-engine says "Duplicated class mappings found with ID": the builder refuses them before the rule is asked.
- A merge Operation given a relational set's id: legend-engine fails on a cast inside its compiler; lite names the id.
- A relational set that names no database compiles on both builds where it is its class's one root or beside
  one; legend-engine refuses the shape itself. The reader skipping it is as on `main`.

## legend-engine's own cases whose answer moves

| Case | Its test, and call | legend-engine | `main` | PR #372 |
|---|---|---|---|---|
| 0138 | `testClassMappingsRootsCount`, 1 | refused: "Class 'test::A' is mapped by 2 set implementations and has 0 roots. There..." | compiles | refused: "Class 'test::A' is mapped by 2 set implementations and has 0 roots. There..." |
| 0139 | `testClassMappingsRootsCount`, 2 | refused: "Class 'test::A' is mapped by 2 set implementations and has 2 roots. There..." | refused: "MappingDefinition 'test::M3' contains multiple ClassMappings for class 'te..." | refused: "Class 'test::A' is mapped by 2 set implementations and has 2 roots. There..." |
| 0156 | `testCrossStoreMappingWithLocalProperties`, 1 | refused: "Can't find class mapping 'p1' in mapping 'test::crossPropertyMappingWithLo..." | compiles | refused: "Can't find class mapping 'p1' in mapping 'test::crossPropertyMappingWithLo..." |
| 0157 | `testCrossStoreMappingWithLocalProperties`, 2 | refused: "Can't find class mapping 'f1' in mapping 'test::crossPropertyMappingWithLo..." | compiles | refused: "Can't find class mapping 'f1' in mapping 'test::crossPropertyMappingWithLo..." |
| 0250 | `testDuplicatedClassMappingIds`, 1 | refused: "Class 'test::A' is mapped by 2 set implementations and has 0 roots. There..." | refused: "MappingDefinition 'test::M3' contains multiple ClassMappings for class 'te..." | refused: "Class 'test::A' is mapped by 2 set implementations and has 0 roots. There..." |
| 0251 | `testDuplicatedClassMappingIds`, 2 | refused: "Class 'test::A' is mapped by 2 set implementations and has 0 roots. There..." | refused: "Duplicated class mappings found with ID 'test_A' in mapping 'test::M3'" | refused: "Class 'test::A' is mapped by 2 set implementations and has 0 roots. There..." |
| 0252 | `testDuplicatedClassMappingIds`, 3 | refused: "Class 'test::A' is mapped by 2 set implementations and has 0 roots. There..." | refused: "Duplicated class mappings found with ID '2' in mapping 'test::M3'" | refused: "Class 'test::A' is mapped by 2 set implementations and has 0 roots. There..." |
| 0253 | `testDuplicatedClassMappingIds`, 4 | refused: "Class 'test::A' is mapped by 2 set implementations and has 0 roots. There..." | refused: "Duplicated class mappings found with ID '1' in mapping 'test::M3'" | refused: "Class 'test::A' is mapped by 2 set implementations and has 0 roots. There..." |
| 0254 | `testDuplicatedClassMappingIds`, 5 | refused: "Class 'test::A' is mapped by 2 set implementations and has 0 roots. There..." | refused: "Duplicated class mappings found with ID '1' in mapping 'test::M3'" | refused: "Class 'test::A' is mapped by 2 set implementations and has 0 roots. There..." |
| 0256 | `testDuplicatedEnumerationMappingIds`, 1 | refused: "Duplicated enumeration mappings found with ID 'test_B' in mapping 'test::M..." | compiles | refused: "Duplicated enumeration mappings found with ID 'test_B' in mapping 'test::M..." |
| 0257 | `testDuplicatedEnumerationMappingIds`, 2 | refused: "Duplicated enumeration mappings found with ID 'test_B' in mapping 'test::M..." | compiles | refused: "Duplicated enumeration mappings found with ID 'test_B' in mapping 'test::M..." |
| 0258 | `testDuplicatedEnumerationMappingIds`, 3 | refused: "Duplicated enumeration mappings found with ID '2' in mapping 'test::M3'" | compiles | refused: "Duplicated enumeration mappings found with ID '2' in mapping 'test::M3'" |
| 0259 | `testDuplicatedEnumerationMappingIds`, 4 | refused: "Duplicated enumeration mappings found with ID '1' in mapping 'test::M3'" | compiles | refused: "Duplicated enumeration mappings found with ID '1' in mapping 'test::M3'" |
| 0260 | `testDuplicatedEnumerationMappingIds`, 5 | refused: "Duplicated enumeration mappings found with ID '1' in mapping 'test::M3'" | compiles | refused: "Duplicated enumeration mappings found with ID '1' in mapping 'test::M3'" |
| 0268 | `testEnumerationMappingMixedSourceValueType`, 1 | refused: "Only one type of source value (integer, string or an enum) is allowed for..." | compiles | refused: "Only one type of source value (integer, string or an enum) is allowed for..." |
| 0269 | `testEnumerationMappingMixedSourceValueType`, 2 | refused: "Only one type of source value (integer, string or an enum) is allowed for..." | compiles | refused: "Only one type of source value (integer, string or an enum) is allowed for..." |
| 0270 | `testEnumerationMappingMixedSourceValueType`, 3 | refused: "Only one type of source value (integer, string or an enum) is allowed for..." | compiles | refused: "Only one type of source value (integer, string or an enum) is allowed for..." |
| 0277 | `testMappingIncludes`, 2 | refused: "Can't find enumeration mapping 'model_IncType2'" | compiles | refused: "Can't find enumeration mapping 'model_IncType2'" |

Each row holds for the text, the JSON and the model's own build. Cases 0250 to 0254 (`testDuplicatedClassMappingIds`)
were refused on `main` for the id; legend-engine refuses them first for the root count, and so does lite now.
