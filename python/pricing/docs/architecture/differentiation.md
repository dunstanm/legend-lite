# Differentiation

**Not ruled.** `meta::legend::lite::vjp` and `diff` are a language feature the owner has not ruled on (register row
S438). Everything on this page is a prototype until then.

## The language feature (`meta::legend::lite::vjp`, `diff`)

| Call | Gives |
| --- | --- |
| `diff({x \| expr}, point)` | the derivative of a one-argument expression at a point |
| `rel->vjp(~value: r \| expr, ~[columns])` | the relation with `value` and one `d_<column>` per named input column |
| `rel->vjp(~value: r \| expr, ~[columns], ~seed)` | the same, each derivative multiplied by a seed column, so two stages chain |

The compiler rewrites the expression when the query is planned (`ReverseModeAd`): the expression is recorded once as a
tape, shared pieces are staged as columns so each is written once, and the derivative is the reverse sweep over the
tape. The database computes every value; Java rearranges the program and computes nothing (the fold rule).

- A user function is differentiated through its body: no derivative is declared for it.
- A branch keeps its guard on the way forward and on the way back, so an untaken arm is never evaluated.
- The SQL grows by a fixed amount per level of nesting, where the plain value written as an `extend` grows about
  tenfold per level (see the notebook).

What it does not do: differentiate through a join, a window or an aggregate in one call. `vjp` is to the columns of
the row the expression reads; crossing rows is a gather before it and a sum of seeded derivatives after it.

*Checked by:* `ReverseModeAdTest`, `VjpSqlTest`, `VjpIntegrationTest`.
