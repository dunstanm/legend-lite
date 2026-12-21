package com.legend.error;

/**
 * THE KIND OF A COMPILE ERROR, AND ITS SENTENCE (phase D's D1.6, W7 of docs/records/d-plan-2026-11-16.md, 2026-11-16):
 * a compile error the user's model or query causes, named by its kind and its operands (the names the error is about:
 * an element's, a type's, a count). ONE CATALOG, its words upstream's (the user's ruling of 2026-11-21 ~02:40,
 * replacing Q6 of 2026-11-10's "the product's own wording"): a kind's sentence is legend-pure's or legend-engine's,
 * byte for byte, wherever upstream has one -- the product and every audience say it; lite's own words only for a kind
 * upstream has none for (the S170 window frame). Each sentence is a format over the operands, positional
 * ({@code %1$s}, ...); an operand upstream's sentence does not print stays a fact of the record.
 */
public enum CompileKind implements ErrorCode {
    /** An element the text names that the model does not have: its kind's noun and its name. */
    MISSING("Can't find %1$s '%2$s'", Raised.COMPILING),
    /** A profile the text names that the model does not have. */
    MISSING_PROFILE("Can't find the profile '%1$s'", Raised.COMPILING),
    /** A stereotype or a tag a profile does not define: the member's noun, its name, the profile. */
    MISSING_PROFILE_MEMBER("Can't find %1$s '%2$s' in profile '%3$s'", Raised.COMPILING),
    /** A class mapping a union names that its mapping does not have: the set id, the mapping. */
    MISSING_CLASS_MAPPING("Can't find class mapping '%1$s' in mapping '%2$s'", Raised.COMPILING),
    /** A class mapping whose properties read several tables and names none as its main one: the class's name, the
     *  tables (legend-pure's RelationalInstanceSetImplementationProcessor, {@code cls._name()}; the BE audit 2's S2,
     *  2026-11-21: until then the class's path). */
    MAIN_TABLE_UNNAMED("Can't find the main table for class '%1$s'. Please specify a main table using the"
            + " ~mainTable directive.", Raised.COMPILING),
    /** A class mapping whose properties read tables of several databases: the class's name, the databases (legend-pure's
     *  RelationalInstanceSetImplementationProcessor; the BE audit 2's S2, 2026-11-21: until then lite's own prose,
     *  "Inconsistent database definitions for the mapping of class"). */
    MAIN_TABLE_DATABASES_INCONSISTENT("Can't find the main table for class '%1$s'. Inconsistent database definitions"
            + " for the mapping", Raised.COMPILING),
    /** An association declaring another number of properties than two: the association's path (legend-engine's
     *  AssociationCompilerExtension, its first pass; raised where the element is read into the model, which holds an
     *  association as its two ends). */
    ASSOCIATION_PROPERTIES("Expected 2 properties for an association '%1$s'", Raised.COMPILING),
    /** A class extending a type that is not a class: the class's name, the supertype. */
    INVALID_SUPERTYPE("Invalid supertype: '%1$s' cannot extend '%2$s' as it is not a class.", Raised.COMPILING),
    /** A generic type given another number of arguments than it declares: the arguments' kind (type, multiplicity),
     *  the number given, the type as declared. */
    TYPE_ARGUMENTS_COUNT("Wrong %1$s arguments count (%2$s) for type: %3$s", Raised.COMPILING),
    /** A type given another number of type variables than it declares: the number given, the type as declared. */
    TYPE_VARIABLES_COUNT("Wrong type variables count (%1$s) for type: %2$s", Raised.COMPILING),
    /** A row's cell read at an offset the row does not have: the offset, the row's size. legend-pure raises it at run
     *  (its {@code at} native, {@code natives/essentials/collection/index/At.java}). */
    ELEMENT_AT_OFFSET("The system is trying to get an element at offset %1$s where the collection is of size %2$s",
            Raised.RUNNING),
    /** A window frame whose literal start is after its end (the P2 checkpoint audit's M4, 2026-11-16: legend-pure's
     *  sentence was the product's until then). */
    WINDOW_FRAME_INVERTED("Invalid window frame boundary - lower bound of window frame cannot be greater than the upper"
            + " bound!", Raised.RUNNING),
    /** A window frame whose computed bounds, read by how they are written (-(n) before the current row, any other n
     *  after it), start after they end (register S170). Lite's own refusal, raised COMPILING: legend-engine computes
     *  the bound and runs {@code rows(1 - $n, 0)} for n = 2, its rows.pure assert firing only on the numbers it
     *  computes (the BE audit's finding 2, 2026-11-21: it was marked RUNNING). */
    WINDOW_FRAME_COMPUTED_INVERTED("Invalid window frame boundary - a computed bound's direction is read from how it"
            + " is written (-(n) is n before the current row, any other n after it), and this frame then starts after"
            + " where it ends: write the bound before the current row as -(n) (docs/SEMANTICS_REGISTER.md S170)",
            Raised.COMPILING),
    /** A relation column, or a value cast to a class, of a type the relation runtime does not hold: the type. legend-
     *  engine raises it at run, in its words (the relation natives, {@code AggregationShared}, {@code
     *  RelationNativeImplementation}; PCT's {@code testVariantColumn_modelOutputNotSupported} asserts it inside
     *  {@code assertError}). */
    TYPE_NOT_SUPPORTED_YET("The type %1$s is not supported yet!", Raised.RUNNING),
    /** A sub-day unit for {@code timeBucket} of a StrictDate. legend-engine raises it at run, in its words
     *  ({@code TimeBucketShared}; PCT's {@code timeBucket::strictDate} tests assert it inside {@code assertError}). */
    STRICT_DATE_BUCKET_UNIT("Unsupported duration unit for StrictDate. Units can only be: [YEARS, DAYS, MONTHS, WEEKS]",
            Raised.RUNNING),
    /** A class mapping id two sets of a mapping's include closure share: the first such id, the mapping (legend-engine's
     *  MappingValidator.validateMappingElementIds; the BE audit 2's M1, 2026-11-21: until then the ids listed with
     *  their mappings, lite's own). */
    DUPLICATE_CLASS_MAPPING_IDS("Duplicated class mappings found with ID '%1$s' in mapping '%2$s'", Raised.COMPILING),
    /** A mapping that lists one include twice: the include as written, the mapping (J10 of the edge audit, 2026-11-17;
     *  legend-engine's MappingCompilerExtension). */
    DUPLICATE_MAPPING_INCLUDE("Duplicated mapping include '%1$s' in mapping '%2$s'", Raised.COMPILING),
    /** An enumeration mapping id two enumeration mappings of a mapping's include closure share: the first such id,
     *  the mapping (legend-engine's MappingValidator.validateMappingElementIds, MappingValidator.java:255 at the pin;
     *  legend-pure refuses it too, "Duplicate mapping found with id"; 2026-12-19, the engine's own compile tests). */
    DUPLICATE_ENUMERATION_MAPPING_IDS("Duplicated enumeration mappings found with ID '%1$s' in mapping '%2$s'",
            Raised.COMPILING),
    /** An enumeration mapping whose source values are of more than one kind (text, whole numbers, another
     *  enumeration's values): the enumeration mapping's id, the mapping (legend-engine's
     *  MappingValidator.validateEnumerationMappings, MappingValidator.java:157 at the pin; legend-pure refuses it too,
     *  "Only one source Type is allowed for an Enumeration Mapping"; 2026-12-19). */
    ENUMERATION_MAPPING_SOURCE_TYPES("Only one type of source value (integer, string or an enum) is allowed for"
            + " enumeration mapping", Raised.COMPILING),
    /** A property mapping whose first join is written with a join type: the property, the mapping (legend-engine's
     *  HelperRelationalBuilder.validatePropertyMappings, HelperRelationalBuilder.java:1933 at the pin; legend-pure's
     *  grammar reads no join type there; 2026-12-19, the engine's own compile tests). */
    FIRST_JOIN_TYPED("Do not support specifying join type for the first join in the classMapping.", Raised.COMPILING),
    /** An association mapping's line naming a property its association does not have: the property, the association
     *  (legend-engine's HelperRelationalBuilder, HelperRelationalBuilder.java:1720 at the pin; legend-pure: "The
     *  property 'x' is unknown in the Element"; 2026-12-19). */
    MISSING_ASSOCIATION_PROPERTY("Can't find property '%1$s' in association '%2$s'", Raised.COMPILING),
    /** A mapping line, of a set or inside an embedded mapping, naming a property its class neither declares nor
     *  inherits: the property, then the class and its supertypes by name in legend-pure's resolution order, then Any
     *  (legend-engine's HelperModelBuilder.getAppliedProperty, HelperModelBuilder.java:516 at the pin; 2026-12-19).
     *  */
    MISSING_PROPERTY_IN_HIERARCHY("Can't find property '%1$s' in [%2$s]", Raised.COMPILING),
    /** A class a mapping maps by several sets of which not exactly one is the root: the class, how many sets, how many
     *  roots (legend-engine's MappingCompilerExtension, MappingCompilerExtension.java:162 at the pin; legend-pure
     *  refuses it too, in nearly the same words; 2026-12-19: until then two sets and no root loaded). */
    CLASS_MAPPING_ROOTS("Class '%1$s' is mapped by %2$s set implementations and has %3$s roots. There should be"
            + " exactly one root set implementation for the class, and it should be marked with a '*'",
            Raised.COMPILING),
    /** A store the text names that the model does not have (J10 of the edge audit, 2026-11-17; legend-engine's
     *  PureModel.getStore, PureModel.java:1241 at the pin; the BE audit 2's S8, 2026-11-21, corrected the citation). */
    MISSING_STORE("The store '%1$s' can't be found.", Raised.COMPILING),
    /** An element name the model defines more than once (J10 of the edge audit, 2026-11-17; legend-engine's
     *  PureModelContextDataValidator, PureModelContextDataValidator.java:53 at the pin; the BE audit 2's S8,
     *  2026-11-21, corrected the citation). */
    DUPLICATE_ELEMENT("Duplicated element '%1$s'", Raised.COMPILING),
    /** A class declaring one stored property twice: the class's name, the property (legend-pure's ClassValidator;
     *  the BE audit 2's S1, 2026-11-21: legend-engine compiles the model with a warning, "Found duplicated property",
     *  which lite said until then). */
    DUPLICATE_PROPERTY("Property conflict on class %1$s: property '%2$s' defined more than once", Raised.COMPILING),
    /** A default value on an optional property: the property (J10 of the edge audit, 2026-11-17; legend-pure's
     *  PropertyValidator). */
    DEFAULT_ON_OPTIONAL("Default values are supported only for mandatory fields, and property '%1$s' is optional.",
            Raised.COMPILING),
    /** An enumeration declaring a value twice: the enumeration's path, its duplicated values sorted and joined by
     *  ", " (legend-pure's EnumerationValidator; the BE audit 2's S1, 2026-11-21: legend-engine warns, "Found duplicated
     *  value", which lite said until then). */
    DUPLICATE_ENUM_VALUE("Enumeration %1$s has duplicate values: %2$s", Raised.COMPILING),
    /** A database condition's column its table or view does not have: the column, the relation's name (legend-pure's
     *  DatabaseProcessor, "in the table" for a view too; the BE audit 2's M1, 2026-11-21: until then lite added the
     *  condition and the database). */
    MISSING_STORE_COLUMN("The column '%1$s' can't be found in the table '%2$s'", Raised.COMPILING),
    /** A database condition's table the database does not have: the table, its schema ("default" where none is
     *  written), the database's name (legend-pure's DatabaseProcessor; the BE audit 2's M1, 2026-11-21: until then
     *  lite gave no schema, the database's path and the condition). */
    MISSING_STORE_TABLE("The table '%1$s' can't be found in the schema '%2$s' in the database '%3$s'",
            Raised.COMPILING),
    /** A database's join whose condition names no table: the join's name and its database are facts of the record
     *  (legend-engine's HelperRelationalBuilder.processDatabaseJoinSecondPass at the pin, 4.145.0, when it compiles
     *  the database, whether a mapping uses the join or not; the normalizer on demand, 2026-12-17, the user: "yeah that
     *  is a user error so should be compile error right?"). */
    JOIN_NO_TABLE("A join must refer to at least one table", Raised.COMPILING),
    /** A database's join whose condition names more than two tables (legend-engine's, as {@link #JOIN_NO_TABLE}). */
    JOIN_MANY_TABLES("A join can only contain 2 tables. Please use Join chains (using '>') in your mapping in order to "
            + "compose many of them.", Raised.COMPILING),
    /** A database's join whose condition names one table and no {@code {target}}: a self join with no direction
     *  (legend-engine's, as {@link #JOIN_NO_TABLE}). */
    JOIN_UNDIRECTED_SELF("The system can only find one table in the join. Please use the '{target}' notation in order "
            + "to define a directed self join.", Raised.COMPILING),
    /** A database's filter whose condition is a bare column or literal, not a condition: the filter, its database
     *  (lite's words; legend-pure's parser and legend-engine's compiler both refuse one, each its own way: the
     *  normalizer on demand, the design's amendment of 2026-12-18). */
    FILTER_NOT_A_CONDITION("The filter '%1$s' of the database '%2$s' is not a condition: a filter compares, tests "
            + "for null or calls a function", Raised.COMPILING),
    /** A view that maps one column name twice: the name, the view (legend-pure's ViewProcessor; legend-engine
     *  compiles such a view and reads the first mapping of the name, so the rule is legend-pure's edition's and
     *  lite's: views follow the edition, the user, 2026-12-19). */
    VIEW_COLUMN_REPEATED("Multiple columns named '%1$s' found in view %2$s", Raised.COMPILING),
    /** A view none of whose columns names a root table: the view (both upstream compilers', one sentence:
     *  legend-pure's ViewProcessing.identifyMainTable and legend-engine's HelperRelationalBuilder.identifyMainTable at
     *  the pins. A column that calls a function over two columns, or reads a literal, names none: {@code
     *  compiler.element.ViewRecord}; views follow the edition, 2026-12-20: until then lite's own words). */
    VIEW_NO_MAIN_TABLE("Unable to determine mainTable for View: %1$s", Raised.COMPILING),
    /** A view whose columns name more than one root table: the view, the tables' names sorted and joined by a comma
     *  (both upstream compilers', as {@link #VIEW_NO_MAIN_TABLE}; a column that navigates joins names the table its
     *  chain starts from). */
    VIEW_MAIN_TABLES("View: %1$s contains multiple main tables: [%2$s] there should be only one root Table for Views",
            Raised.COMPILING),
    /** A join a view navigates, in a column, a group-by key or its filter, that its database and the databases it
     *  includes do not declare: the join, the database's name (legend-pure's sentence, its DatabaseProcessor's;
     *  legend-engine refuses it too, in its own words. Until 2026-12-20 the view's lift met it, in lite's words,
     *  where no shape lite cannot write came first). */
    VIEW_JOIN_MISSING("The join '%1$s' has not been found in the database '%2$s'", Raised.COMPILING),
    /** A view's filter no database declares: the filter; the name of the database that was to declare it is a fact
     *  of the record (legend-pure's sentence; legend-engine refuses it too, in its own words, naming the database.
     *  A filter reached through joins is held to the same, which until 2026-12-20 nothing checked). */
    VIEW_FILTER_MISSING("The filter '%1$s' has not been found.", Raised.COMPILING),
    /** A view's column that reads a table of a database the view's own neither is nor includes, or a join's {@code
     *  {target}}, which has no table: the view, its database's path, the table's name, {@code null} for a {@code
     *  {target}} (legend-pure's ViewProcessing.validateColumnReferencesOnlyReferToOneDB; legend-engine has the check
     *  as a TODO and compiles such a view, so the rule is legend-pure's edition's and lite's: views follow the
     *  edition, the user, 2026-12-19). */
    VIEW_TABLE_OF_ANOTHER_DATABASE("All tables referenced in View: %1$s should come from the View's owning or included"
            + " DB: '%2$s', table: '%3$s' does not", Raised.COMPILING),
    /** A view whose filter reads a table the view does not join: the view, the table, the view's root table. Both
     *  upstream compilers compile such a view, and every query on it fails in legend-engine 4.145.0 ("T2 not found in
     *  unionBase, root, subselect", run 2026-12-20): an error of the model raised at run, which lite's edition refuses
     *  at compile and every edition at the first query that reads the view (check what is asked, the user,
     *  2026-12-20, docs/decisions/check-what-is-asked.md). */
    VIEW_TABLE_NOT_JOINED("The view %1$s reads the table '%2$s' in its filter, which it does not join: its root table"
            + " is '%3$s'", Raised.RUNNING),
    /** An array lambda ({@code array_filter}, {@code array_transform}, {@code array_reduce}) whose collection is a
     *  column not declared SEMISTRUCTURED: the column, {@code ?} for a join's {@code {target}} column (legend-engine's
     *  HelperRelationalBuilder.resolveArrayElementType at the pin, 4.145.0, as every array-lambda kind here: the
     *  sentence is its own, and legend-pure has no such grammar; a view's column and a JSON column are refused too,
     *  as the real engine refuses them, 2026-12-19). */
    ARRAY_LAMBDA_COLUMN_NOT_SEMISTRUCTURED("An array lambda operates on semi-structured data, but column '%1$s' is "
            + "not declared SEMISTRUCTURED", Raised.COMPILING),
    /** An array lambda whose collection is an {@code extractFromSemiStructured} naming a scalar type: the type as
     *  written. */
    ARRAY_LAMBDA_NOT_A_COLLECTION("An array lambda needs a collection: extract it with an array type such as "
            + "'INTEGER[]', or as 'SEMISTRUCTURED' when the shape is not known; found '%1$s'", Raised.COMPILING),
    /** An array lambda whose collection is an {@code array_transform} whose body is no typed extraction. */
    ARRAY_LAMBDA_TRANSFORM_ELEMENT("The element type of an array_transform used as a collection is only known when its "
            + "body is an extractFromSemiStructured naming a type", Raised.COMPILING),
    /** An array lambda whose collection is anything else (a function's result, a join's column, a literal, a
     *  lambda's parameter, an {@code array_reduce}). */
    ARRAY_LAMBDA_ELEMENT_UNKNOWN("An array lambda operates on a semi-structured column, an extractFromSemiStructured "
            + "of one, or another array operation; the element type cannot be determined otherwise", Raised.COMPILING),
    /** An element type an array lambda's collection names that its parameter cannot hold: the name, in capitals,
     *  its {@code []} taken off. */
    ARRAY_LAMBDA_ELEMENT_TYPE("'%1$s' is not a type an array lambda can bind its parameter to", Raised.COMPILING),
    /** An array lambda of another number of parameters than its function takes: the function, the number it takes,
     *  the number written. */
    ARRAY_LAMBDA_PARAMETERS("'%1$s' takes a lambda of %2$s parameter(s), found %3$s", Raised.COMPILING),
    /** An {@code array_reduce} of another number of arguments than three. */
    ARRAY_REDUCE_ARGUMENTS("'array_reduce' takes a collection, a lambda and a starting value", Raised.COMPILING),
    /** An {@code array_reduce} whose starting value is not a string or a whole number (legend-engine's
     *  resolveAccumulatorType; the real engine refuses a decimal one as well, its test of the value's class naming
     *  the column type {@code Double} where it means the number: followed, as its answer, 2026-12-19). */
    ARRAY_REDUCE_STARTING_VALUE("The starting value of 'array_reduce' must be a literal, so the accumulator can be "
            + "typed from it", Raised.COMPILING),
    /** A lambda's parameter read where no lambda around it declares it: the parameter. */
    LAMBDA_PARAMETER_NOT_IN_SCOPE("The lambda parameter '%1$s' is not in scope", Raised.COMPILING),
    /** A lambda written anywhere but as the second argument of an array function (lite's words: legend-engine's
     *  compiler fails on one with no sentence, an UnsupportedOperationException reported as "Error in" the
     *  element). */
    LAMBDA_OUT_OF_PLACE("A lambda is written only as the second argument of 'array_filter', 'array_transform' or "
            + "'array_reduce'", Raised.COMPILING),
    /** An {@code extractFromSemiStructured} whose path has a {@code [*]} segment and whose type is not a string
     *  (legend-engine's desugarWildcardExtraction, as the two kinds below). */
    WILDCARD_EXTRACTION_TYPE("The type of an extractFromSemiStructured with a [*] segment must be a literal",
            Raised.COMPILING),
    /** A {@code [*]} path whose type carries no {@code []}: the type as written. */
    WILDCARD_EXTRACTION_NOT_AN_ARRAY("A path containing [*] returns a collection, so its type must carry the array "
            + "suffix: '%1$s[]' rather than '%1$s'", Raised.COMPILING),
    /** A {@code [*]} path with nothing between two wildcards, or before the first: the path. */
    WILDCARD_EXTRACTION_EMPTY_SEGMENT("'%1$s' has an empty segment around a [*]", Raised.COMPILING),
    /** A table's milestoning clause naming a column the table does not declare: the column (legend-engine's
     *  HelperRelationalBuilder.getMilestoneColumn at the pin, 4.145.0, its clauses read in the order written and a
     *  clause's columns in its own; legend-pure refuses the same table, "Column: x not found in Table: T". Run
     *  through both, 26 tables, 2026-12-20). */
    MILESTONING_COLUMN_MISSING("Milestone column '%1$s' not found on table definition", Raised.COMPILING),
    /** A database condition's schema the database and its includes do not declare: the schema, the database's name
     *  (legend-pure's DatabaseProcessor.findTableForAlias, checked before the table; the BE audit 3's S1, 2026-11-21:
     *  until then the table's sentence). */
    MISSING_STORE_SCHEMA("The schema '%1$s' can't be found in the database '%2$s'", Raised.COMPILING),
    /** A Data element's table of no rows, not even a header: the element, the table (lite's own words: a project's
     *  data, no upstream sentence; stage B's BE, 2026-11-21: until then the plan carried the sentence). */
    DATA_TABLE_EMPTY("the Data element %1$s fills %2$s with no rows, not even a header", Raised.COMPILING),
    /** A Data element's table no Database of the model declares: the element, the table (lite's own words). */
    DATA_TABLE_UNDECLARED("the Data element %1$s fills %2$s, which no Database of the model declares",
            Raised.COMPILING),
    /** A Data element's table more than one Database declares: the element, the table, the Databases (lite's own). */
    DATA_TABLE_DECLARED_TWICE("the Data element %1$s fills %2$s, which more than one Database declares %3$s",
            Raised.COMPILING),
    /** A mapping's {@code include dataspace} of a data space with no default execution context: the data space
     *  (legend-engine's DataSpaceIncludedMappingHandler.resolveMapping; run on the engine runner at the pin,
     *  2026-12-20). */
    DATA_SPACE_INCLUDE_NO_DEFAULT("Dataspace %1$s has no default execution context and cannot be included as a"
            + " mapping.", Raised.COMPILING),
    /** A data space's default execution context that names none of its contexts: the name written, the data space
     *  (legend-engine's DataSpaceCompilerExtension, its first pass; run on the engine runner at the pin, 2026-12-20).
     *  Lite raises it where a mapping includes the data space. */
    DATA_SPACE_DEFAULT_CONTEXT_UNKNOWN("Default execution context '%1$s' does not match any existing execution"
            + " contexts", Raised.COMPILING),
    /** A mapping's {@code include dataspace} that names an element that is not a data space: its path (lite's own
     *  words: legend-engine fails with an internal ClassCastException, run on the engine runner at the pin,
     *  2026-12-20). */
    DATA_SPACE_INCLUDE_NOT_A_DATA_SPACE("'%1$s' is not a data space, so a mapping cannot include it as one",
            Raised.COMPILING),
    /** A mapping's {@code include dataspace} of a data space whose default execution context names neither a mapping
     *  nor a mapping provider: the context, the data space (lite's own words: the grammar refuses such a context, so
     *  only a model given as JSON writes one). */
    DATA_SPACE_CONTEXT_NO_MAPPING("The execution context '%1$s' of data space %2$s names no mapping and no mapping"
            + " provider, so it cannot be included as a mapping", Raised.COMPILING);

    private final String sentence;
    private final Raised raised;

    CompileKind(String sentence, Raised raised) {
        this.sentence = sentence;
        this.raised = raised;
    }

    /** WHERE UPSTREAM RAISES A KIND, stated on every kind -- no default (the user's ruling of 2026-11-21, "D", and
     *  the question of ~03:40: "is it just empirical ... or is it some knowable knowledge"): from how Pure works, read
     *  in the pinned sources. {@link #COMPILING}: legend-pure's compiler or legend-engine's (PureModel, its compiler
     *  extensions, legend-pure's validators -- each kind's javadoc names its upstream source): the
     *  program does not load. {@link #RUNNING}: a function's evaluation -- a native's code, or an {@code assert} in a
     *  Pure function's body -- each kind citing its source. */
    public enum Raised {
        COMPILING,
        RUNNING
    }

    /** Whether legend-pure (or legend-engine's Pure) raises this error when the expression RUNS, not when the program
     *  compiles -- read from the pinned sources, the kind's javadoc citing them. Lite finds it while planning; in a
     *  test body it is planned as a failure and raised at its turn, where an {@code assertError} catches it as
     *  upstream's does. Any other compile error in a test body refuses the body at planning (the user's ruling of
     *  2026-11-21, "D"; {@code testexecutionplan.Failures#planned}). */
    public boolean atRun() {
        return raised == Raised.RUNNING;
    }

    /** Whether {@code e} is an error whose kind its upstream raises when the expression runs ({@link #atRun}): what
     *  lite's edition refuses at compile and the others at the first query that reaches it (check what is asked,
     *  2026-12-20, docs/decisions/check-what-is-asked.md). */
    public static boolean raisedAtRun(Throwable e) {
        return e instanceof LegendError le && le.record() != null && le.record().code() instanceof CompileKind k
                && k.atRun();
    }

    @Override
    public String family() {
        return "compile";
    }

    /** The number of values this kind's sentence names: its highest {@code %n$s} (the BE audit 5's L6, 2026-11-21: a
     *  reader checks a record's values by it, never by String.format's failure). A record carries at least these; it
     *  may carry more, facts its sentence does not print (the BE audit 6's L-2). */
    public int arity() {
        int most = 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("%(\\d+)\\$s").matcher(sentence);
        while (m.find()) {
            most = Math.max(most, Integer.parseInt(m.group(1)));
        }
        return most;
    }

    /** Lite's sentence of this kind over {@code operands}. */
    @Override
    public String sentence(java.util.List<String> operands) {
        return String.format(java.util.Locale.ROOT, sentence, operands.toArray());
    }
}
