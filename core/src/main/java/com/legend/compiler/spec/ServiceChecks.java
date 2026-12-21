package com.legend.compiler.spec;

import com.legend.compiler.element.TypedFunction;
import com.legend.compiler.element.TypedParameter;
import com.legend.compiler.element.type.ExprType;
import com.legend.compiler.element.type.Multiplicity;
import com.legend.compiler.element.type.PlatformTypes;
import com.legend.compiler.element.type.Type;
import com.legend.error.CompileKind;
import com.legend.error.LegendCompileException;
import com.legend.error.ModelException;
import com.legend.model.ServiceDefinition;
import com.legend.protocol.Protocol;
import com.legend.protocol.spec.LambdaFunction;
import com.legend.protocol.spec.ValueSpecification;

import java.util.List;

/**
 * The rules of a service that type a value, legend-engine's (ServiceCompilerExtensionImpl and HelperServiceBuilder at
 * the pin; legend-pure has no service, so every edition holds them), held by the type-checker's compile check
 * ({@link SpecCompiler#checkEveryBody}); the service's other rules are the model's ({@code ModelIntegrity}). In
 * legend-engine's order: a legacy test's parameter values are typed, and its assertions' parameters; each test's
 * parameter values are typed, then each stands where the query's parameter of its name is written; each post
 * validation's parameters are typed, and its assertions' parameters, and each assertion's one parameter is the query's
 * result, by type and multiplicity.
 */
final class ServiceChecks {

    private ServiceChecks() {
    }

    /** Refuse {@code sv} where one of these rules refuses it. */
    static void check(ServiceDefinition sv, SpecCompiler specs) {
        Protocol.PLegacyServiceTest legacy = sv.test();
        if (legacy != null) {
            List<Protocol.PLegacyServiceTest.PLegacyAssert> asserts = new java.util.ArrayList<>(legacy.asserts());
            legacy.keyedTests().forEach(k -> asserts.addAll(k.asserts()));
            for (Protocol.PLegacyServiceTest.PLegacyAssert a : asserts) {
                // each value and each assertion a program of its own (SpecCompiler.program)
                a.parametersValues().forEach(v -> specs.program(() -> specs.typeTestValue(v)));
                specs.program(() -> parameterTypes(a.assertion(), specs));
            }
        }
        TypedFunction query = query(sv, specs);
        if (sv.testSuites() != null) {
            for (Protocol.PServiceTestSuite suite : sv.testSuites()) {
                for (Protocol.PServiceTestSuite.PSuiteTest test : suite.tests()) {
                    if (test.parameters() == null) {
                        continue;
                    }
                    for (Protocol.PServiceTestSuite.PSuiteParam value : test.parameters()) {
                        specs.program(() -> {
                            ExprType typed = specs.typeTestValue(value.value());
                            TypedParameter parameter = query == null ? null : query.parameters().stream()
                                    .filter(p -> p.name().equals(value.name())).findFirst().orElse(null);
                            if (parameter != null) {
                                requireConforms(parameter, typed, specs);
                            }
                        });
                    }
                }
            }
        }
        List<Protocol.PPostValidation> validations = sv.checked().postValidations();
        if (validations.isEmpty()) {
            return;
        }
        for (Protocol.PPostValidation v : validations) {
            v.parameters().forEach(p -> specs.program(() -> specs.typeQueryBody(p)));
            v.assertions().forEach(a -> specs.program(() -> parameterTypes(a.assertion(), specs)));
        }
        if (query == null) {
            return;
        }
        ExprType result;
        try {
            result = last(specs.compile(query).body());
        } catch (LegendCompileException | com.legend.error.NotImplementedException e) {
            // the query's own refusal, which the compile check reports at the query's function, or lite's gap there,
            // which the first query that reaches it meets: no result to hold the assertions to
            return;
        }
        for (Protocol.PPostValidation v : validations) {
            for (Protocol.PPostValidationAssertion a : v.assertions()) {
                if (a.assertion() instanceof LambdaFunction lf && lf.parameters().size() == 1
                        && lf.parameters().get(0).type() != null) {
                    ExprType declared = specs.declaredParameterType(lf.parameters().get(0));
                    if (!sameType(declared.type(), result.type())
                            || !declared.multiplicity().equals(result.multiplicity())) {
                        throw new ModelException(LegendCompileException.Phase.TYPE,
                                CompileKind.SERVICE_POST_VALIDATION_TYPE,
                                List.of(simple(declared), simple(result)));
                    }
                }
            }
        }
    }

    /** An assertion's parameters' declared types, each one a type of the model (legend-engine types the whole
     *  lambda; lite types its parameters alone: an assertion's body calls legend-engine's own test and validation
     *  library, meta::legend::service::validation's assertTabularDataSetEmpty among it, which lite does not declare,
     *  and lite runs no legacy test or post validation). */
    private static void parameterTypes(ValueSpecification assertion, SpecCompiler specs) {
        if (assertion instanceof LambdaFunction lf) {
            lf.parameters().stream().filter(p -> p.type() != null).forEach(specs::declaredParameterType);
        }
    }

    /** The function the service's query is lifted to ({@code <service>$query}), or null where its query names a
     *  function of the model (a bare path) or none was lifted. */
    private static @com.legend.base.Nullable TypedFunction query(ServiceDefinition sv, SpecCompiler specs) {
        List<TypedFunction> lifted = specs.ctx().findFunction(com.legend.compiler.SynthFqn.query(sv.qualifiedName()));
        return lifted.size() == 1 ? lifted.get(0) : null;
    }

    /** A test's value against the query's parameter (HelperModelBuilder.checkCompatibility at the pin): its type
     *  conforms (but an empty collection's, Nil), then the parameter's multiplicity subsumes the value's. */
    static void requireConforms(TypedParameter parameter, ExprType value, SpecCompiler specs) {
        if (!PlatformTypes.isNil(value.type()) && !specs.conforms(parameter.type(), value.type())) {
            throw new ModelException(LegendCompileException.Phase.TYPE, CompileKind.PARAMETER_VALUE_TYPE,
                    List.of(parameter.name(), value.type().typeName(), parameter.type().typeName()));
        }
        if (parameter.multiplicity() instanceof Multiplicity.Bounded declared
                && value.multiplicity() instanceof Multiplicity.Bounded actual
                && !(actual.lower() >= declared.lower() && (declared.upper() == null
                        || (actual.upper() != null && actual.upper() <= declared.upper())))) {
            throw new ModelException(LegendCompileException.Phase.TYPE,
                    CompileKind.PARAMETER_VALUE_MULTIPLICITY,
                    List.of(parameter.name(), declared.text(), actual.text()));
        }
    }

    /** Whether {@code declared} is {@code result}'s type (legend-engine's genericTypesEqual): the same type, or both
     *  tabular (lite types a TabularDataSet query, legacy {@code project()} among them, as the relation it is, so a
     *  TabularDataSet written for its result is that relation's type). */
    private static boolean sameType(Type declared, Type result) {
        return declared.equals(result) || PlatformTypes.isTdsShaped(declared) && PlatformTypes.isTdsShaped(result);
    }

    /** A type and multiplicity as legend-engine's GenericType.print and Multiplicity.print write them: a class by its
     *  name alone, a generic type of no argument by its raw name. */
    private static String simple(ExprType t) {
        String name = t.type() instanceof Type.GenericType g && g.arguments().isEmpty() ? g.rawFqn()
                : t.type().typeName();
        return com.legend.protocol.Protocol.splitFqn(name)[1] + t.multiplicity().text();
    }

    private static ExprType last(List<com.legend.compiler.spec.typed.TypedSpec> body) {
        return body.get(body.size() - 1).info();
    }
}
