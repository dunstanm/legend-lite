// Copyright 2026 Legend Contributors
// SPDX-License-Identifier: Apache-2.0

package com.legend.compiler.spec;

import com.legend.Compiler;
import com.legend.compiler.element.ModelContext;
import com.legend.compiler.element.TypedFunction;
import com.legend.compiler.spec.typed.TypedFilter;
import com.legend.compiler.spec.typed.TypedMap;
import com.legend.compiler.spec.typed.TypedNewInstance;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A SET THAT EXTENDS ANOTHER IS TYPED FROM ITS PARENT'S TYPING ({@link ExtendedSet}): the rows it reads and the value
 * of each property it inherits stand as the parent's function typed them, and its filter, its own lines and its
 * construction are typed against its own class. What it types as is what its own code types as
 * ({@link ExtendedSetTypings}).
 */
class ExtendedSetTest {

    private static final String CLASSES = """
            Class m::Account { id: String[1]; kind: String[1]; balance: Float[0..1]; owner: m::Owner[0..1]; }
            Class m::Cash extends m::Account { }
            Class m::Margin extends m::Account { limit: Float[0..1]; }
            Class m::Segregated extends m::Cash { }
            Class m::Owner { name: String[1]; }
            Class m::Ledger { id: String[1]; kind: StrictTime[0..1]; balance: Float[0..1]; owner: m::Owner[0..1]; }
            """;

    private static final String STORE = """
            ###Relational
            Database m::DB
            (
               Table ACCOUNT (ID VARCHAR(10) PRIMARY KEY, KIND VARCHAR(10), BALANCE FLOAT, CREDIT_LIMIT FLOAT,
                  SEGREGATED BIT, OWNER_ID VARCHAR(10))
               Table OWNER (ID VARCHAR(10) PRIMARY KEY, NAME VARCHAR(50))
               Join Account_Owner(ACCOUNT.OWNER_ID = OWNER.ID)
               Filter Open(ACCOUNT.BALANCE is not null)
               Filter CashRows(ACCOUNT.KIND = 'CASH')
               Filter MarginRows(ACCOUNT.KIND = 'MARGIN')
               Filter SegregatedRows(ACCOUNT.SEGREGATED = 1)
            )
            """;

    private static final String BASE = """
               *m::Account[base]: Relational
               {
                  ~mainTable [m::DB]ACCOUNT
                  id: [m::DB]ACCOUNT.ID,
                  kind: [m::DB]ACCOUNT.KIND,
                  balance: [m::DB]ACCOUNT.BALANCE,
                  owner: [m::DB]@Account_Owner
               }
               *m::Owner[owner]: Relational { ~mainTable [m::DB]OWNER  name: [m::DB]OWNER.NAME }
            """;

    private static String model(String sets) {
        return CLASSES + STORE + "###Mapping\nMapping m::M\n(\n" + BASE + sets + ")\n";
    }

    private static TypedFunction set(ModelContext ctx, String name) {
        ctx.functionFqns();
        List<TypedFunction> functions = List.copyOf(ctx.findFunction(name));
        assertEquals(1, functions.size(), name);
        return functions.get(0);
    }

    private static TypedMap typed(SpecCompiler compiler, TypedFunction fn) {
        return (TypedMap) compiler.compile(fn).body().get(0);
    }

    private static TypedNewInstance made(TypedMap map) {
        return (TypedNewInstance) map.mapper().body().get(0);
    }

    @Test
    void aSetThatAddsAFilterTakesItsParentsRowsAndValues() {
        ModelContext ctx = Compiler.compileModel(model("""
                   m::Cash[cash] extends [base]: Relational { ~filter [m::DB]CashRows }
                """));
        SpecCompiler compiler = new SpecCompiler(ctx);
        TypedMap parent = typed(compiler, set(ctx, "m::M$class$m::Account"));
        TypedMap child = typed(compiler, set(ctx, "m::M$class$m::Cash"));

        assertEquals("m::Cash", made(child).classFqn());
        assertEquals(List.copyOf(made(parent).properties().keySet()), List.copyOf(made(child).properties().keySet()));
        // a plain column carries no identity: the child's value is the parent's typing itself
        assertSame(made(parent).properties().get("id"), made(child).properties().get("id"));
        assertSame(made(parent).properties().get("balance"), made(child).properties().get("balance"));
        // the child's rows are its own filter over the parent's rows
        TypedFilter filtered = (TypedFilter) child.source();
        assertEquals(parent.source().info().type().toString().replace("RelationStoreAccessor", "Relation"),
                filtered.source().info().type().toString().replace("RelationStoreAccessor", "Relation"));
        assertNoDifference(ctx, 1);
    }

    @Test
    void aSetWithLinesOfItsOwnTypesThoseAndTakesTheRest() {
        ModelContext ctx = Compiler.compileModel(model("""
                   m::Margin[margin] extends [base]: Relational
                   {
                      ~filter [m::DB]MarginRows
                      balance: [m::DB]ACCOUNT.CREDIT_LIMIT,
                      limit: [m::DB]ACCOUNT.CREDIT_LIMIT
                   }
                """));
        SpecCompiler compiler = new SpecCompiler(ctx);
        TypedNewInstance parent = made(typed(compiler, set(ctx, "m::M$class$m::Account")));
        TypedNewInstance child = made(typed(compiler, set(ctx, "m::M$class$m::Margin")));

        assertSame(parent.properties().get("id"), child.properties().get("id"));
        assertSame(parent.properties().get("kind"), child.properties().get("kind"));
        assertNotSame(parent.properties().get("balance"), child.properties().get("balance"));
        assertTrue(String.valueOf(child.properties().get("balance")).contains("CREDIT_LIMIT"));
        assertTrue(child.properties().containsKey("limit"));
        assertNoDifference(ctx, 1);
    }

    @Test
    void aSetThatExtendsASetThatExtendsAnother() {
        ModelContext ctx = Compiler.compileModel(model("""
                   m::Cash[cash] extends [base]: Relational { ~filter [m::DB]CashRows }
                   m::Segregated[segregated] extends [cash]: Relational { ~filter [m::DB]SegregatedRows }
                """));
        SpecCompiler compiler = new SpecCompiler(ctx);
        TypedNewInstance base = made(typed(compiler, set(ctx, "m::M$class$m::Account")));
        TypedNewInstance last = made(typed(compiler, set(ctx, "m::M$class$m::Segregated")));

        assertEquals("m::Segregated", last.classFqn());
        assertSame(base.properties().get("id"), last.properties().get("id"));
        assertNoDifference(ctx, 2);
    }

    @Test
    void aSetOfAnotherClassIsCheckedAgainstItsOwnClass() {
        // m::Ledger is no subclass of m::Account, and its kind is a StrictTime: the parent's value is refused for it
        String model = model("""
                   *m::Ledger[ledger] extends [base]: Relational { ~filter [m::DB]Open }
                """);
        List<String> errors = Compiler.compileErrors(model);
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.get(0).contains("m::M$class$m::Ledger")
                && errors.get(0).contains("property 'kind' of 'm::Ledger': expected StrictTime, got String"), errors.get(0));
        assertNoDifference(Compiler.compileModel(model), 1);
    }

    @Test
    void aPropertyRefusedInTheParentIsRefusedInTheChildsOwnWords() {
        // the parent maps a string column to a StrictTime property: refused there, and in the child in the child's words
        String model = """
                Class m::Account { id: String[1]; kind: String[1]; cutoff: StrictTime[0..1]; }
                Class m::Cash extends m::Account { }
                """ + STORE + """
                ###Mapping
                Mapping m::M
                (
                   *m::Account[base]: Relational
                   {
                      ~mainTable [m::DB]ACCOUNT
                      id: [m::DB]ACCOUNT.ID,
                      kind: [m::DB]ACCOUNT.KIND,
                      cutoff: [m::DB]ACCOUNT.KIND
                   }
                   m::Cash[cash] extends [base]: Relational { ~filter [m::DB]CashRows }
                )
                """;
        List<String> errors = Compiler.compileErrors(model);
        assertEquals(2, errors.size(), errors.toString());
        assertTrue(errors.stream().anyMatch(e -> e.contains("m::M$class$m::Account")
                && e.contains("property 'cutoff' of 'm::Account': expected StrictTime, got String")), errors.toString());
        assertTrue(errors.stream().anyMatch(e -> e.contains("m::M$class$m::Cash")
                && e.contains("property 'cutoff' of 'm::Cash': expected StrictTime, got String")), errors.toString());

        ModelContext ctx = Compiler.compileModel(model);
        SpecCompiler compiler = new SpecCompiler(ctx);
        TypedNewInstance parent = made(typed(compiler, set(ctx, "m::M$class$m::Account")));
        TypedNewInstance child = made(typed(compiler, set(ctx, "m::M$class$m::Cash")));
        // the values the parent's function typed are still the child's
        assertSame(parent.properties().get("id"), child.properties().get("id"));
        assertNotSame(parent.properties().get("cutoff"), child.properties().get("cutoff"));
        assertNoDifference(ctx, 1);
    }

    @Test
    void aSetWhoseParentRaisesIsTypedFromItsOwnCode() {
        // the parent's filter calls a function nothing defines: its function raises, and the child, which has a filter
        // of its own, compiles
        String model = CLASSES + STORE.replace("Filter Open(", "Filter Broken(noSuchFn(ACCOUNT.KIND) = 1)\n   Filter Open(")
                + """
                ###Mapping
                Mapping m::M
                (
                   *m::Account[base]: Relational
                   {
                      ~filter [m::DB]Broken
                      ~mainTable [m::DB]ACCOUNT
                      id: [m::DB]ACCOUNT.ID,
                      kind: [m::DB]ACCOUNT.KIND,
                      balance: [m::DB]ACCOUNT.BALANCE
                   }
                   m::Cash[cash] extends [base]: Relational { ~filter [m::DB]CashRows }
                   m::Margin[margin] extends [base]: Relational { ~filter [m::DB]MarginRows }
                )
                """;
        List<String> errors = Compiler.compileErrors(model);
        assertEquals(1, errors.size(), errors.toString());
        assertTrue(errors.get(0).contains("m::M$class$m::Account") && errors.get(0).contains("noSuchFn"), errors.toString());
        assertNoDifference(Compiler.compileModel(model), 2);
    }

    @Test
    void aWrongFilterOfTheChildsOwnIsItsError() {
        String model = CLASSES + STORE.replace("Filter CashRows(ACCOUNT.KIND = 'CASH')",
                "Filter CashRows(ACCOUNT.KIND = 'CASH' and ACCOUNT.NO_SUCH_COLUMN = 1)")
                + "###Mapping\nMapping m::M\n(\n" + BASE + """
                   m::Cash[cash] extends [base]: Relational { ~filter [m::DB]CashRows }
                )
                """;
        List<RuntimeException> asTyped = Compiler.compileFailures(model, com.legend.compiler.spec.edition.Edition.LITE);
        assertEquals(1, asTyped.size(), asTyped.toString());
        assertTrue(String.valueOf(asTyped.get(0).getMessage()).contains("NO_SUCH_COLUMN"), asTyped.toString());
    }

    /** Every generated function of {@code ctx} types as its own code does, and {@code extending} sets extend another,
     *  each taking a part of its parent's typing. */
    private static void assertNoDifference(ModelContext ctx, int extending) {
        ExtendedSetTypings.Found found = ExtendedSetTypings.of(ctx);
        assertEquals(List.of(), found.differences());
        assertEquals(extending, found.extending());
    }
}
