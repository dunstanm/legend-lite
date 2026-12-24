# Two empty sides are equal where one is computed (no corpus test)

**What was wrong.** `X.all()->filter(x|$x.a == $x.b)`, `a` mapped to `toLower(T.A)`: a row where both are empty was left
out, and left out of the negation too. Legend-engine keeps it in the first (4.145.0, asked over strings, integers and
enumerations; `nullSafeEqualsOperation` in pureToSQLQuery.pure).

**The cause.** Lite writes the null-safe equality where both sides are declared possibly empty. A property mapped to an
expression was read as the expression's own type, and `toLower` answers exactly one value.

**What changed.** A property mapped to an expression keeps the property's `[0..1]`, as a navigation does
(`Substitution.absentWith`). A column still says for itself whether it may be empty.

**Test.** `EqualityOfOptionalValuesIntegrationTest`.
