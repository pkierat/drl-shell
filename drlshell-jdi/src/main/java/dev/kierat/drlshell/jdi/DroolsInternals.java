package dev.kierat.drlshell.jdi;

/**
 * Every Drools-internal name this module names by string rather than by import (`d-strings` of
 * `docs/tasks/M20/jdi-machinery.adoc`). This module never depends on {@code kie-api} or {@code
 * drools-core} - every Drools type it touches lives in another process and is reached as a JDI
 * {@code ReferenceType}/{@code Field}/{@code Method} mirror looked up by name - so the coupling to
 * a Drools upgrade is exactly this one file and the characterization test that pins it ({@code
 * d-pin}, {@code DroolsInternalsCharacterizationIT}).
 *
 * <p>{@code ImportGuardTest} enforces that nothing else in {@code src/main/java} names {@code
 * org.drools}/{@code org.kie} at all - a class name held as a string here is not an import, and
 * is the whole point.
 */
public final class DroolsInternals {

    /** The session class this module parks against - measured on an ordinary session. */
    public static final String SESSION_CLASS = "org.drools.kiesession.session.StatefulKnowledgeSessionImpl";

    /** Brackets every public session operation; parked at its exit, where it reads 0. */
    public static final String END_OPERATION_METHOD = "endOperation";

    /** The field the park's quiescent instant is read from. */
    public static final String OP_COUNTER_FIELD = "opCounter";

    /** False means opCounter is not maintained at all. */
    public static final String IS_THREAD_SAFE_METHOD = "isThreadSafe";

    // T-5/T-6: the working-memory and rule-base-metadata read paths. Every one of these is a
    // published kie-api method name - not an internal one, the way endOperation/opCounter are -
    // but d-strings' own discipline is that every Drools name lives here regardless, so the
    // blast radius of any future rename is this file, not a search across the module.

    /** {@code KieSession.getObjects()} - {@code d-batch}'s own aggregate accessor ({@code X1}). */
    public static final String GET_OBJECTS_METHOD = "getObjects";

    /** {@code Collection.toArray()} - batches every element of a collection into one round trip. */
    public static final String TO_ARRAY_METHOD = "toArray";

    /** {@code KieSession.getKieBase()}. */
    public static final String GET_KIE_BASE_METHOD = "getKieBase";

    /** {@code KieBase.getKiePackages()}. */
    public static final String GET_KIE_PACKAGES_METHOD = "getKiePackages";

    /** {@code KiePackage.getFactTypes()}. */
    public static final String GET_FACT_TYPES_METHOD = "getFactTypes";

    /** {@code KiePackage.getRules()} - silently includes queries, filtered by knowledge type. */
    public static final String GET_RULES_METHOD = "getRules";

    /** {@code KiePackage.getQueries()}. */
    public static final String GET_QUERIES_METHOD = "getQueries";

    /** {@code KiePackage.getGlobalVariables()}. */
    public static final String GET_GLOBAL_VARIABLES_METHOD = "getGlobalVariables";

    /** {@code Rule.getName()} / {@code Query.getName()} / {@code FactField.getName()} / {@code Global.getName()}. */
    public static final String GET_NAME_METHOD = "getName";

    /** {@code FactType.getSimpleName()} - a different method name than {@link #GET_NAME_METHOD}. */
    public static final String GET_SIMPLE_NAME_METHOD = "getSimpleName";

    /** {@code FactType.getFields()}. */
    public static final String GET_FIELDS_METHOD = "getFields";

    /**
     * {@code FactField.getType()} (a {@code Class}) / {@code Global.getType()} (already a {@code
     * String}, measured directly rather than assumed identical) - the same method name, two
     * different return shapes, each caller's own business to know which.
     */
    public static final String GET_TYPE_METHOD = "getType";

    /**
     * {@code kie-api}'s own {@code Rule} exposes neither salience nor agenda group; the runtime
     * object behind every {@code Rule} is {@code RuleImpl}, in {@code drools-base}, not
     * {@code kie-api} - this one is a genuine internal, reached the identical way
     * {@code endOperation} is.
     */
    public static final String RULE_IMPL_CLASS = "org.drools.base.definitions.rule.impl.RuleImpl";

    /** {@code RuleImpl.getKnowledgeType()} - filters to {@code RULE}, never a query. */
    public static final String GET_KNOWLEDGE_TYPE_METHOD = "getKnowledgeType";

    /** The {@code KnowledgeType} enum constant naming an ordinary rule, read back via {@code Enum.name()}. */
    public static final String KNOWLEDGE_TYPE_RULE = "RULE";

    /** {@code Enum.name()} - inherited, reached the same way any other method on a mirrored object is. */
    public static final String ENUM_NAME_METHOD = "name";

    public static final String GET_SALIENCE_VALUE_METHOD = "getSalienceValue";
    public static final String IS_MAIN_AGENDA_GROUP_METHOD = "isMainAgendaGroup";
    public static final String GET_AGENDA_GROUP_METHOD = "getAgendaGroup";
    public static final String IS_NO_LOOP_METHOD = "isNoLoop";
    public static final String IS_LOCK_ON_ACTIVE_METHOD = "isLockOnActive";
    public static final String GET_DIALECT_METHOD = "getDialect";

    /** {@code KieSession.getGlobals()}, then {@code Globals.get(String)} for one global's current value. */
    public static final String GET_GLOBALS_METHOD = "getGlobals";

    public static final String GLOBALS_GET_METHOD = "get";

    // T-6: pendingActivations() has no point-in-time kie-api query at all (this project's own
    // local engine tracks matches with a persistent AgendaEventListener instead, which a
    // stateless remote reader cannot install) - found by reflecting the fixture's own live
    // agenda before writing any of this: session.getAgenda() -> DefaultAgenda ->
    // getAgendaGroupsManager() -> getAgendaGroups() (an array, not a Collection - still one
    // batched round trip) -> each group's getActivations() -> each RuleAgendaItem's
    // getRuleExecutor().getActiveMatches() (a TupleList, walked node by node - getFirst()/
    // getNext(), not batchable) -> each match's getRule().getName(), getSalience(), getObjects().
    // Every name below is internal (drools-core/drools-tms), not kie-api, the same trade
    // RuleImpl already makes.

    public static final String GET_AGENDA_METHOD = "getAgenda";
    public static final String GET_AGENDA_GROUPS_MANAGER_METHOD = "getAgendaGroupsManager";
    public static final String GET_AGENDA_GROUPS_METHOD = "getAgendaGroups";
    public static final String GET_ACTIVATIONS_METHOD = "getActivations";
    public static final String GET_RULE_EXECUTOR_METHOD = "getRuleExecutor";
    public static final String GET_ACTIVE_MATCHES_METHOD = "getActiveMatches";
    public static final String GET_FIRST_METHOD = "getFirst";
    public static final String GET_NEXT_METHOD = "getNext";
    public static final String GET_RULE_METHOD = "getRule";
    public static final String GET_SALIENCE_METHOD = "getSalience";
    // A match's own getObjects() shares GET_OBJECTS_METHOD's name with KieSession.getObjects() -
    // genuinely the same text, not a second constant for it.

    // T-10: writes. FactType.newInstance()/set()/getField() are the identical kie-api surface
    // FactCodec already uses locally; KieSession.insert()/update()/delete()/getFactHandle()/
    // setGlobal()/fireAllRules() are the same published methods every read primitive already
    // reaches through GET_OBJECTS_METHOD/GET_GLOBALS_METHOD.

    public static final String NEW_INSTANCE_METHOD = "newInstance";
    public static final String SET_METHOD = "set";
    public static final String GET_FIELD_METHOD = "getField";
    public static final String INSERT_METHOD = "insert";
    public static final String UPDATE_METHOD = "update";
    public static final String DELETE_METHOD = "delete";
    public static final String GET_FACT_HANDLE_METHOD = "getFactHandle";
    public static final String SET_GLOBAL_METHOD = "setGlobal";
    public static final String FIRE_ALL_RULES_METHOD = "fireAllRules";
    public static final String SET_FOCUS_METHOD = "setFocus";

    // M21 (docs/tasks/M21/idle-reads.adoc), d-names/T-1: the frozen-read path - a walk of
    // drools-core's own object store, entirely by field, so it works against a target with no
    // thread available to run code at all. Confirmed by javap/sources against drools-core and
    // drools-kiesession 10.2.0 before any code was written, the same discipline T-6/T-10 already
    // followed for a method name. The chain: session.entryPointsManager (NamedEntryPointsManager)
    // -> .defaultEntryPoint (NamedEntryPoint, declared InternalWorkingMemoryEntryPoint) ->
    // .objectStore (ClassAwareObjectStore, declared ObjectStore) -> .concreteStores (a
    // CopyOnWriteArrayList, declared List) -> each element's .identityMap (FactHandleMap) ->
    // .facts (an IdentityHashMap for the identity behaviour every declared type uses by default,
    // declared Map) -> .table (a JDK name, stays local to the reader, not here). Two more,
    // independent of that chain: .size on the object store itself, and .threadSafe, reached via
    // session.ruleSessionConfig - a ninth name the plan's own count of eight did not list
    // separately, found while building on it rather than assumed from the design document alone.

    /** The session's own field holding its {@code NamedEntryPointsManager}. */
    public static final String ENTRY_POINTS_MANAGER_FIELD = "entryPointsManager";

    /** {@code NamedEntryPointsManager}'s own field holding the default entry point. */
    public static final String DEFAULT_ENTRY_POINT_FIELD = "defaultEntryPoint";

    /** {@code NamedEntryPoint}'s own field holding its {@code ClassAwareObjectStore}. */
    public static final String OBJECT_STORE_FIELD = "objectStore";

    /** {@code ClassAwareObjectStore}'s own field holding one store per concrete class seen. */
    public static final String CONCRETE_STORES_FIELD = "concreteStores";

    /** Each concrete class store's own field holding its identity-keyed {@code FactHandleMap}. */
    public static final String IDENTITY_MAP_FIELD = "identityMap";

    /** {@code FactHandleMap}'s own field - an {@code IdentityHashMap} keyed by the fact itself. */
    public static final String FACTS_FIELD = "facts";

    /**
     * The {@code Class} each concrete class store holds, declared private on {@code
     * AbstractClassStore}. Read to skip a store whose type a listing did not name, before a single
     * fact is read out of it.
     */
    public static final String STORED_CLASS_FIELD = "storedClass";

    /** {@code ClassAwareObjectStore}'s own fact count - one round trip, no walk. */
    public static final String OBJECT_STORE_SIZE_FIELD = "size";

    /** The session's own field holding its {@code RuleSessionConfiguration}. */
    public static final String RULE_SESSION_CONFIG_FIELD = "ruleSessionConfig";

    /** {@code RuleSessionConfiguration}'s own field - {@code d-preflight}'s structural read. */
    public static final String THREAD_SAFE_FIELD = "threadSafe";

    // M24 T-5 (docs/tasks/M24/waiting-and-watching.adoc), d-trigger: the operation-boundary
    // trigger. startOperation and endOperation bracket every one of the five InternalOperationType
    // constants (FIRE, INSERT, UPDATE, DELETE, SET_GLOBAL - no QUERY), on the identical class
    // Park already filters on, so one more breakpoint location plus one nested enum class is the
    // whole of what this needs - no per-type machinery. The five constant names below are never
    // spelled out as their own DroolsInternals entries: they are read by name directly against
    // this module's own OperationBoundary.OperationType.name(), which was chosen to match them
    // exactly, so a second copy of the same five strings would only be a place for the two lists
    // to drift apart.

    /** Brackets every public session operation at its entry, where opCounter reads 1. */
    public static final String START_OPERATION_METHOD = "startOperation";

    /** The nested enum naming which operation is bracketed - read off Drools 10.2.0 sources. */
    public static final String INTERNAL_OPERATION_TYPE_CLASS =
            "org.drools.core.common.ReteEvaluator$InternalOperationType";

    private DroolsInternals() {
    }
}
