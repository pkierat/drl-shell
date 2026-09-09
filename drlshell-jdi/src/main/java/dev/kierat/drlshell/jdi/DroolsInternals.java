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

    /** The session class {@code Q-18} parks against - measured on an ordinary session. */
    public static final String SESSION_CLASS = "org.drools.kiesession.session.StatefulKnowledgeSessionImpl";

    /** {@code Q-18}: brackets every public session operation; parked at its exit, where it reads 0. */
    public static final String END_OPERATION_METHOD = "endOperation";

    /** {@code Q-18}: the field the park's quiescent instant is read from. */
    public static final String OP_COUNTER_FIELD = "opCounter";

    /** {@code Q-18}'s third caveat: false means opCounter is not maintained at all. */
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

    /** {@code KiePackage.getRules()} - {@code C-15}: silently includes queries, filtered by knowledge type. */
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
     * {@code kie-api}'s own {@code Rule} exposes neither salience nor agenda group ({@code
     * C-15}); the runtime object behind every {@code Rule} is {@code RuleImpl}, in {@code
     * drools-base}, not {@code kie-api} - this one is a genuine internal, reached the identical
     * way {@code endOperation} is.
     */
    public static final String RULE_IMPL_CLASS = "org.drools.base.definitions.rule.impl.RuleImpl";

    /** {@code RuleImpl.getKnowledgeType()} - {@code C-15}'s own filter: {@code RULE}, never a query. */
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

    private DroolsInternals() {
    }
}
