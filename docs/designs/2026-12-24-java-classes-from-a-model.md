# Java classes generated from a class model (2026-12-24)

Not yet signed off.

**In one line:** a command reads a Pure model and writes one plain Java file for each class and enumeration, for a
person to compile in their own Java project.

## The problem

Lite has no such generator, and the user ruled it in (2026-12-23: "generating java pojos from class models that people
can then use in their java project"). Legend-engine's is a Pure program,
`meta::external::language::java::generation::featureBased`. No service, command or build plugin in its repository offers
it to a person; only its own tests and legend-engine's plan generator call it. We ran it, at the pinned release, on the
corpus's classes and those of the projects beside it (3,238 classes, 75 enumerations; two projects it cannot parse
left out):

- **With boxed types** (`Integer`, `Float`) it writes 3,307 files and all compile.
- **With primitive types** 1,058 of the 3,307 files do not compile: it writes `this.getCount() != null` for an `int`.
  Three of its six working tests expect source with that error.
- **It leaves out every association end,** without saying so: a `Person` has no `getFirm()`. The models hold 712
  associations.
- **Its types lose values:** a Pure Integer becomes a 32-bit `Integer`, a Float a single-precision `Float`.
- **It refuses** a class with two supertypes (one in the corpus) and a `StrictTime`. It writes an enumeration value
  named `dark blue` as it stands, which does not compile.

## The rulings it rests on

The parity program (this feature is in scope). Upstream fidelity: each difference below goes in one register row, ruled
by signing this page. The world map: upstream's Pure program is read as the spec, neither ported nor run; lite's
generator is its own Java over the compiled model. The execution tenet: it reads types, never data, so it computes no
value. It changes no ruling.

## The approach

**What a person runs**, a command of the server program, as `load` is:

    legend-lite generate-java --model PATH... --out FOLDER [--only NAME]... [--style bean|constructor]

`--only` takes a class or a package, and brings what its classes refer to. A build runs the command as a step. It writes
nothing if any class is refused, and never overwrites a file it did not write.

**What they get:** Java 8 source that needs no library, in the package the model has (`risk::RiskFactor` is
`risk.RiskFactor`). There are upstream's two styles: `bean` (an empty constructor, getters and setters) and
`constructor` (final fields, one constructor, getters). Both have `equals`, `hashCode` and `toString`.

| In the model | In Java |
|---|---|
| String, Boolean, Integer, Float | `String`, `Boolean`, `Long`, `Double`; always boxed, so an absent value is `null` |
| Decimal, Number | `BigDecimal`, `Number` |
| StrictDate, DateTime, StrictTime | `LocalDate`, `ZonedDateTime`, `LocalTime` |
| Date, which may be a day or a time | `Temporal`, which holds either (upstream: `ZonedDateTime`, which needs a time) |
| `[1]` and `[0..1]`; any other multiplicity | the type; a `List` of it |
| an enumeration | an `enum` |
| one supertype | `extends` |
| several supertypes | `extends` the first; the others' properties are copied in |
| an association | in `bean`, a field, getter and setter on each end, left out of `equals`, `hashCode` and `toString`, which would loop. In `constructor`, left out: two final objects cannot point at each other |
| a milestoned class or property | as upstream: the property once, as declared; no date fields |
| derived properties, constraints, default values | not written; the class's comment names them |
| a relation, a measure, any type not listed | refused, naming the class and property |

A name stays as the model has it, changed only where Java forbids it (`class` becomes `_class`); upstream also turns
`firstURL` into `firstUrl`. Two names that become the same Java name are refused. There is no `@Generated` annotation
(gone from Java since 11) and no Jackson one; a comment names the source class.

**Where it lives:** a package of its own in `core/`, `com.legend.javaclasses`, from the compiled model to file names and
text. It reaches the compiler's model and nothing later; the command in `server/` writes the files. An architecture rule
holds that planning and execution never reach it, so no plan can carry its Java.

## What it will not do

Write a derived property or a constraint in Java (that would be a second evaluator). Read or write JSON, or run queries
from the classes. Offer primitives, `Optional`, records, builders, or a choice of single features. Match upstream's text
or line breaks. A server route, a library call or a Maven plugin can come later, when someone needs one.

## The proof

- **A throwaway prototype** of these rules, on the same models: 3,310 files in each style, generated in under a second,
  and all compile. It refused two classes, each with a relation-typed property. Two source files were left out because
  lite does not compile their models alone: one uses a measure, one a path. It did not write `toString`, the comments or
  the command.
- **The measure, as a test on every pull request:** every corpus class generated in both styles, compiled, loaded, and
  its fields, accessors and constructor checked against the model; the refused classes are a named list.
- **The floor:** upstream's 8 tests. Six have an expected source, compared by shape (members, names, types) with the
  differences above listed; `MODEL_VERSION`, which one of them expects, becomes an option. The two marked to fix expect
  an empty text, so there is nothing to match.
- **Behaviour:** set, get, `equals`, `hashCode` and `toString` run on generated classes, with nulls, lists, a subclass
  and an association that loops.

## Tier and landing

Tier 2 (`core/`). Two pull requests: the generator with its tests, architecture rule and register row; then the command
and its page for users.

## For the user to decide

1. **Number types.** Recommended: `Long` and `Double`. Upstream's `Integer` and `Float` cannot hold every value a query
   returns.
2. **Associations.** Recommended: include them in `bean`. Without them a person cannot walk the model.
3. **Several supertypes.** Recommended: extend the first and copy the rest. The cost is that the object is not an
   instance of the second type in Java. The alternative is to refuse, as upstream does.
4. **The floor by shape, not text.** Recommended, because half of upstream's expected results do not compile.
5. **The command first.** Recommended: it works with any build tool. The alternative is a server route.
