package dev.kierat.drlshell.jdi;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.function.Function;

import com.sun.jdi.BooleanValue;
import com.sun.jdi.IntegerValue;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.Value;
import com.sun.jdi.VirtualMachine;

import org.jspecify.annotations.Nullable;

import dev.kierat.drlshell.spi.AwaitResult;
import dev.kierat.drlshell.spi.Engine;
import dev.kierat.drlshell.spi.EngineIdleException;
import dev.kierat.drlshell.spi.EngineRefusedException;
import dev.kierat.drlshell.spi.EngineStaleReferenceException;
import dev.kierat.drlshell.spi.FactRef;
import dev.kierat.drlshell.spi.FactSnapshot;
import dev.kierat.drlshell.spi.FieldDescriptor;
import dev.kierat.drlshell.spi.FireReport;
import dev.kierat.drlshell.spi.GlobalDescriptor;
import dev.kierat.drlshell.spi.LimitedFacts;
import dev.kierat.drlshell.spi.OperationBoundary;
import dev.kierat.drlshell.spi.PendingActivation;
import dev.kierat.drlshell.spi.Primitive;
import dev.kierat.drlshell.spi.QueryDescriptor;
import dev.kierat.drlshell.spi.ReadBudget;
import dev.kierat.drlshell.spi.RuleDescriptor;
import dev.kierat.drlshell.spi.TypeDescriptor;
import dev.kierat.drlshell.spi.WaitDeadline;

/**
 * {@code T-6} of {@code docs/tasks/M20/jdi-machinery.adoc}: {@link Engine}, backed by one {@link
 * JdiAttachment}. Every read primitive parks ({@code d-park}) - including the rule-base metadata
 * ones ({@code types}/{@code rules}/{@code queries}/{@code globals}), which {@code d-park}'s own
 * ideal has unparked and cached. <b>That is a named, deliberate deviation from the plan, not an
 * oversight:</b> building the genuinely structural (invocation-free) path for {@code KieBase}
 * navigation would mean walking {@code drools-core}'s internal package/rule/type graph by field
 * rather than by method, the same depth of reverse engineering the facts probe needed - and
 * unlike facts, nothing measured here suggested the metadata path is hot enough to
 * need it. Every one of these primitives is still correct and parks safely; only the "free"
 * unparked-and-cached property is deferred, tracked as future work rather than silently dropped.
 *
 * <p><b>{@code T-7} / {@code d-ids}:</b> ids are minted by a {@link FactIdRegistry} this class
 * owns - one per {@code JdiEngine}, matching one per attachment - keyed by the target's own
 * {@code ObjectReference.uniqueID()}. The generation is {@link JdiAttachment#generation()},
 * minted locally rather than read from the target: {@code ObjectReference.uniqueID()} is unique
 * only <em>within</em> one target VM, not across separate VM instances, so two independent
 * fixture restarts measured identical during this task minted the identical session uniqueID -
 * reusing it as the generation would have made a restart invisible, exactly the hazard {@code
 * d-ids} exists to name. {@link #fact} checks a reference's generation before its id, so a
 * {@code $N} minted by an engine this one has never heard of is reported stale rather than
 * absent - {@code US-42}'s tenth scenario, {@code Y10}'s own shape, now proved on the transport
 * side too.
 */
public final class JdiEngine implements Engine {

    private final JdiAttachment attachment;
    private final FactIdRegistry factIds = new FactIdRegistry();
    private final Set<Primitive> declared;
    private final Capability.Mode mode;
    private final MetadataCache metadataCache;

    /**
     * {@code declared} is the connector's own business ({@code d-capability}); {@code mode} is
     * what the connector attached under. {@code threadSafe} is not a parameter here - {@link
     * JdiAttachment#attach} already refuses any attachment whose session reports {@code
     * isThreadSafe()=false} before a {@link JdiAttachment} can exist at all, so it is always
     * {@code true} for the whole life of any {@code JdiEngine} - narrowing {@link Capability}'s
     * own third axis structurally rather than by a flag this class would have to keep in sync.
     *
     * <p>{@code types}/{@code rules}/{@code queries}/{@code globals} are read exactly once, here,
     * and cached for this engine's whole life, because a rule base changes only when someone
     * updates it and this transport never offers a way to. A target already
     * idle at construction leaves the cache empty rather than failing the attachment over it -
     * the identical "declined empty" shape every unsupported primitive already answers with.
     */
    public JdiEngine(JdiAttachment attachment, Set<Primitive> declared, Capability.Mode mode) {
        this.attachment = attachment;
        this.declared = Set.copyOf(declared);
        this.mode = mode;
        this.metadataCache = cacheMetadata();
    }

    private MetadataCache cacheMetadata() {
        try {
            return attachment.park(this::readMetadata);
        } catch (EngineIdleException e) {
            return MetadataCache.EMPTY;
        }
    }

    /**
     * {@code M24 T-3}: the bound a read or write actually parks with - the ambient {@link
     * WaitDeadline} when a command set one, {@code fallback} (this primitive's own standing
     * bound) when nothing overrode it. Every write keeps {@code DEFAULT_PARK_TIMEOUT} as its own
     * fallback today, exactly as before this milestone - only an explicit {@code --wait} changes
     * that, including for the writes that had no fallback of their own to fall through to at all.
     */
    private static Duration effectiveBound(Duration fallback) {
        return WaitDeadline.current().orElse(fallback);
    }

    private MetadataCache readMetadata(ThreadReference thread) {
        return new MetadataCache(readTypes(thread), readRules(thread), readQueries(thread), readGlobals(thread));
    }

    private record MetadataCache(List<TypeDescriptor> types, List<RuleDescriptor> rules,
            List<QueryDescriptor> queries, List<GlobalDescriptor> globals) {
        static final MetadataCache EMPTY = new MetadataCache(List.of(), List.of(), List.of(), List.of());
    }

    @Override
    public boolean supports(Primitive primitive) {
        return Capability.supports(declared, mode, true, primitive);
    }

    @Override
    public Optional<Description> describe() {
        return Optional.of(new Description("Drools (attached)", attachment.generation()));
    }

    @Override
    public OptionalLong engineGeneration() {
        return OptionalLong.of(attachment.generation());
    }

    @Override
    public List<TypeDescriptor> types() {
        return metadataCache.types();
    }

    @Override
    public List<FactSnapshot> facts(@Nullable String typeName) {
        // M21 / d-order: park first, frozen second, never the other way round - a working
        // service answers through the shallower kie-api coupling, and only a target that could
        // not offer a park at all falls all the way to a walk of drools-core's own object store.
        // Read here, on the caller's thread: the budget is ambient per thread, and a park's work
        // need not run on the thread that asked for it.
        int maxFacts = ReadBudget.current().orElse(WorkingMemoryReader.DEFAULT_MAX_FACTS_PER_READ);
        try {
            return attachment.park(effectiveBound(JdiAttachment.FALLBACK_PARK_TIMEOUT),
                    thread -> readFacts(thread, typeName, maxFacts));
        } catch (EngineIdleException e) {
            return attachment.frozenAtQuiescence(effectiveBound(JdiAttachment.DEFAULT_FROZEN_QUIESCENCE_TIMEOUT),
                    () -> readFactsFrozen(typeName, maxFacts));
        }
    }

    /**
     * Reads at most {@code limit} facts, on either read path, and so is never refused for the size
     * of the session: the budget bounds how many facts a listing reads, and this reads fewer.
     */
    @Override
    public LimitedFacts facts(@Nullable String typeName, int limit) {
        try {
            return attachment.park(effectiveBound(JdiAttachment.FALLBACK_PARK_TIMEOUT), thread -> {
                WorkingMemoryReader.Gathered gathered = typeName == null
                        ? WorkingMemoryReader.readSomeFactReferences(attachment.sessionInstance(), thread, limit)
                        : WorkingMemoryReader.readSomeFactReferencesOfType(attachment.sessionInstance(), typeName,
                                limit);
                return limited(gathered, typeName, fact -> toSnapshot(fact, thread));
            });
        } catch (EngineIdleException e) {
            return attachment.frozenAtQuiescence(effectiveBound(JdiAttachment.DEFAULT_FROZEN_QUIESCENCE_TIMEOUT),
                    () -> limited(typeName == null
                            ? WorkingMemoryReader.readSomeFactReferencesFrozen(attachment.sessionInstance(), limit)
                            : WorkingMemoryReader.readSomeFactReferencesOfType(attachment.sessionInstance(),
                                    typeName, limit),
                            typeName, this::toSnapshotFrozen));
        }
    }

    private static LimitedFacts limited(WorkingMemoryReader.Gathered gathered, @Nullable String typeName,
            Function<ObjectReference, FactSnapshot> snapshot) {
        return new LimitedFacts(listing(gathered.references(), typeName, JdiEngine::typeNameOf, snapshot),
                gathered.live());
    }

    @Override
    public Optional<FactSnapshot> fact(FactRef ref) {
        // US-42's tenth scenario: a reference minted under a generation this engine no longer
        // holds is reported stale, never as an ordinary "not found" - a discarded local session
        // and "the service restarted" here are the same failure shape either way. Checked before
        // the id registry lookup: a fresh JdiEngine after reattachment has an empty
        // FactIdRegistry of its own, so an unminted-here id would otherwise read as an innocent
        // decline instead of naming what actually happened.
        requireCurrentGeneration(ref);
        OptionalLong uniqueId = factIds.uniqueIdFor(ref.id());
        if (uniqueId.isEmpty()) {
            return Optional.empty();
        }
        try {
            return attachment.park(effectiveBound(JdiAttachment.FALLBACK_PARK_TIMEOUT),
                    thread -> readOneFact(thread, uniqueId.getAsLong()));
        } catch (EngineIdleException e) {
            return attachment.frozenAtQuiescence(effectiveBound(JdiAttachment.DEFAULT_FROZEN_QUIESCENCE_TIMEOUT),
                    () -> readOneFactFrozen(uniqueId.getAsLong()));
        }
    }

    @Override
    public List<RuleDescriptor> rules() {
        return metadataCache.rules();
    }

    @Override
    public List<QueryDescriptor> queries() {
        return metadataCache.queries();
    }

    @Override
    public List<GlobalDescriptor> globals() {
        // US-59: read live, with the cached snapshot as the idle fallback - the one departure
        // from d-metadata's own "cache it once" treatment of the other three, and for a reason
        // that only applies here. That argument is "a rule base changes only when someone
        // updates it and this transport never offers a way to", which is true of types, rules
        // and queries and false of a global's *value*: setGlobal ships (T-10), so this engine
        // itself can change what a cached answer would go on reporting. Found by WritesIT, which
        // wrote "reassigned" and read back the value cached at construction. The shape is
        // d-order's, deliberately: park first, fall back second, so a service too idle to offer
        // a park still answers from the snapshot rather than failing outright.
        try {
            return attachment.park(effectiveBound(JdiAttachment.FALLBACK_PARK_TIMEOUT), this::readGlobals);
        } catch (EngineIdleException e) {
            return metadataCache.globals();
        }
    }

    @Override
    public List<PendingActivation> pendingActivations() {
        return attachment.park(effectiveBound(JdiAttachment.DEFAULT_PARK_TIMEOUT), this::readPendingActivations);
    }

    // -------------------------------------------------------------------- types

    private List<TypeDescriptor> readTypes(ThreadReference thread) {
        List<TypeDescriptor> result = new ArrayList<>();
        for (ObjectReference kiePackage : kiePackages(thread)) {
            for (Value factTypeValue : collectionOf(kiePackage, DroolsInternals.GET_FACT_TYPES_METHOD, thread)) {
                result.add(toTypeDescriptor((ObjectReference) factTypeValue, thread));
            }
        }
        return result.stream().sorted(Comparator.comparing(TypeDescriptor::name)).toList();
    }

    private TypeDescriptor toTypeDescriptor(ObjectReference factType, ThreadReference thread) {
        String name = stringOf(JdiInvoke.invokeNoArg(factType, thread, DroolsInternals.GET_SIMPLE_NAME_METHOD));
        List<FieldDescriptor> fields = new ArrayList<>();
        for (Value fieldValue : collectionOf(factType, DroolsInternals.GET_FIELDS_METHOD, thread)) {
            ObjectReference field = (ObjectReference) fieldValue;
            String fieldName = stringOf(JdiInvoke.invokeNoArg(field, thread, DroolsInternals.GET_NAME_METHOD));
            String fieldType = classSimpleName(field, thread);
            fields.add(new FieldDescriptor(fieldName, fieldType));
        }
        return new TypeDescriptor(name, fields);
    }

    private String classSimpleName(ObjectReference declaring, ThreadReference thread) {
        Value classValue = JdiInvoke.invokeNoArg(declaring, thread, DroolsInternals.GET_TYPE_METHOD);
        Value simpleName = JdiInvoke.invokeNoArg((ObjectReference) classValue, thread,
                DroolsInternals.GET_SIMPLE_NAME_METHOD);
        return stringOf(simpleName);
    }

    // -------------------------------------------------------------------- facts

    private List<FactSnapshot> readFacts(ThreadReference thread, @Nullable String typeName, int maxFacts) {
        // A narrowed listing walks the object store even at a park: getObjects() answers every fact,
        // so it can neither skip another type's facts nor bound the listing by the type's own count.
        List<ObjectReference> facts = typeName == null
                ? WorkingMemoryReader.readAllFactReferences(attachment.sessionInstance(), attachment.sessionType(),
                        thread, maxFacts)
                : WorkingMemoryReader.readFactReferencesOfType(attachment.sessionInstance(), typeName, maxFacts);
        return listing(facts, typeName, JdiEngine::typeNameOf, fact -> toSnapshot(fact, thread));
    }

    /**
     * The facts a listing returns: all of them when {@code typeName} is null, otherwise those whose
     * simple class name is {@code typeName}. Both read paths list through here.
     *
     * <p>The type is checked before the snapshot, never after it. A fact's type is JDI metadata the
     * shell already holds, while a snapshot costs a {@code getValues} round trip and an invocation
     * per object-valued field, all of it spent on a thread the service is waiting for. Checked
     * afterwards, a listing of a type with no live facts among 200 others snapshotted all 200: it
     * cost 83-86 ms against 89-91 ms for the full listing, where checked first it costs 28-30 ms,
     * the price of an empty park ({@code NarrowedListingCostIT}).
     */
    static <F> List<FactSnapshot> listing(List<F> facts, @Nullable String typeName,
            Function<F, String> typeOf, Function<F, FactSnapshot> snapshot) {
        List<FactSnapshot> result = new ArrayList<>();
        for (F fact : facts) {
            if (typeName == null || typeName.equals(typeOf.apply(fact))) {
                result.add(snapshot.apply(fact));
            }
        }
        return result;
    }

    private static String typeNameOf(ObjectReference fact) {
        return simpleNameOf(fact.referenceType().name());
    }

    /**
     * Not a listing, so not bounded by the listing budget: it snapshots one fact, however many
     * references it has to gather to find it.
     */
    private Optional<FactSnapshot> readOneFact(ThreadReference thread, long uniqueId) {
        List<ObjectReference> facts = WorkingMemoryReader.readAllFactReferences(attachment.sessionInstance(), thread);
        for (ObjectReference fact : facts) {
            if (fact.uniqueID() == uniqueId) {
                return Optional.of(toSnapshot(fact, thread));
            }
        }
        return Optional.empty();
    }

    private FactSnapshot toSnapshot(ObjectReference fact, ThreadReference thread) {
        return toSnapshot(fact, value -> ValueRendering.render(value, thread));
    }

    // -------------------------------------------------------------------- facts (frozen, T-7)

    private List<FactSnapshot> readFactsFrozen(@Nullable String typeName, int maxFacts) {
        List<ObjectReference> facts = typeName == null
                ? WorkingMemoryReader.readAllFactReferencesFrozen(attachment.sessionInstance(), maxFacts)
                : WorkingMemoryReader.readFactReferencesOfType(attachment.sessionInstance(), typeName, maxFacts);
        return listing(facts, typeName, JdiEngine::typeNameOf, this::toSnapshotFrozen);
    }

    private Optional<FactSnapshot> readOneFactFrozen(long uniqueId) {
        List<ObjectReference> facts = WorkingMemoryReader.readAllFactReferencesFrozen(attachment.sessionInstance());
        for (ObjectReference fact : facts) {
            if (fact.uniqueID() == uniqueId) {
                return Optional.of(toSnapshotFrozen(fact));
            }
        }
        return Optional.empty();
    }

    private FactSnapshot toSnapshotFrozen(ObjectReference fact) {
        // The fact itself is passed as the root of the walk, not merely as the thing whose
        // fields are being read: a domain model whose value object points back at its owner
        // (measured 2026-09-14 - it is the ordinary shape, not an exotic one) would otherwise
        // render the whole fact a second time inside one of its own fields.
        return toSnapshot(fact, ValueRendering.frozenRenderer(fact));
    }

    private FactSnapshot toSnapshot(ObjectReference fact, Function<Value, String> renderer) {
        int id = factIds.idFor(fact.uniqueID());
        String typeName = typeNameOf(fact);
        List<FactSnapshot.Field> fields = WorkingMemoryReader.readAllFields(fact).entrySet().stream()
                .map(entry -> new FactSnapshot.Field(entry.getKey().name(), simpleNameOf(entry.getKey().typeName()),
                        renderer.apply(entry.getValue())))
                .toList();
        return new FactSnapshot(new FactRef(id, attachment.generation()), typeName, fields);
    }

    // -------------------------------------------------------------------- rules / queries

    private List<RuleDescriptor> readRules(ThreadReference thread) {
        List<RuleDescriptor> result = new ArrayList<>();
        for (ObjectReference kiePackage : kiePackages(thread)) {
            for (Value ruleValue : collectionOf(kiePackage, DroolsInternals.GET_RULES_METHOD, thread)) {
                ObjectReference rule = (ObjectReference) ruleValue;
                if (isOrdinaryRule(rule, thread)) {
                    result.add(toRuleDescriptor(rule, thread));
                }
            }
        }
        return result;
    }

    /** {@code KiePackage.getRules()} silently includes queries too. */
    private boolean isOrdinaryRule(ObjectReference rule, ThreadReference thread) {
        Value knowledgeType = JdiInvoke.invokeNoArg(rule, thread, DroolsInternals.GET_KNOWLEDGE_TYPE_METHOD);
        Value name = JdiInvoke.invokeNoArg((ObjectReference) knowledgeType, thread, DroolsInternals.ENUM_NAME_METHOD);
        return DroolsInternals.KNOWLEDGE_TYPE_RULE.equals(stringOf(name));
    }

    private RuleDescriptor toRuleDescriptor(ObjectReference rule, ThreadReference thread) {
        String name = stringOf(JdiInvoke.invokeNoArg(rule, thread, DroolsInternals.GET_NAME_METHOD));
        int salience = intOf(JdiInvoke.invokeNoArg(rule, thread, DroolsInternals.GET_SALIENCE_VALUE_METHOD));
        boolean mainAgendaGroup =
                boolOf(JdiInvoke.invokeNoArg(rule, thread, DroolsInternals.IS_MAIN_AGENDA_GROUP_METHOD));
        String agendaGroup = mainAgendaGroup ? null
                : stringOf(JdiInvoke.invokeNoArg(rule, thread, DroolsInternals.GET_AGENDA_GROUP_METHOD));
        boolean noLoop = boolOf(JdiInvoke.invokeNoArg(rule, thread, DroolsInternals.IS_NO_LOOP_METHOD));
        boolean lockOnActive = boolOf(JdiInvoke.invokeNoArg(rule, thread, DroolsInternals.IS_LOCK_ON_ACTIVE_METHOD));
        String dialect = stringOf(JdiInvoke.invokeNoArg(rule, thread, DroolsInternals.GET_DIALECT_METHOD));
        return new RuleDescriptor(name, salience, agendaGroup, noLoop, lockOnActive, dialect);
    }

    private List<QueryDescriptor> readQueries(ThreadReference thread) {
        List<QueryDescriptor> result = new ArrayList<>();
        for (ObjectReference kiePackage : kiePackages(thread)) {
            for (Value queryValue : collectionOf(kiePackage, DroolsInternals.GET_QUERIES_METHOD, thread)) {
                String name = stringOf(
                        JdiInvoke.invokeNoArg((ObjectReference) queryValue, thread, DroolsInternals.GET_NAME_METHOD));
                result.add(new QueryDescriptor(name));
            }
        }
        return result;
    }

    // -------------------------------------------------------------------- globals

    private List<GlobalDescriptor> readGlobals(ThreadReference thread) {
        ObjectReference globals =
                (ObjectReference) JdiInvoke.invokeNoArg(attachment.sessionInstance(), thread,
                        DroolsInternals.GET_GLOBALS_METHOD);
        List<GlobalDescriptor> result = new ArrayList<>();
        for (ObjectReference kiePackage : kiePackages(thread)) {
            for (Value globalValue : collectionOf(kiePackage, DroolsInternals.GET_GLOBAL_VARIABLES_METHOD, thread)) {
                ObjectReference global = (ObjectReference) globalValue;
                String name = stringOf(JdiInvoke.invokeNoArg(global, thread, DroolsInternals.GET_NAME_METHOD));
                // Global.getType() already answers a String (the fully-qualified type name) -
                // measured directly, unlike FactField.getType(), which answers a Class and needs
                // classSimpleName's own extra invocation.
                String type = simpleNameOf(stringOf(JdiInvoke.invokeNoArg(global, thread,
                        DroolsInternals.GET_TYPE_METHOD)));
                Value value = JdiInvoke.invoke(globals, thread, DroolsInternals.GLOBALS_GET_METHOD, 1,
                        List.of(attachment.virtualMachine().mirrorOf(name)));
                result.add(new GlobalDescriptor(name, type, ValueRendering.render(value, thread)));
            }
        }
        return result;
    }

    // -------------------------------------------------------------------- pending activations

    private List<PendingActivation> readPendingActivations(ThreadReference thread) {
        ObjectReference agenda =
                (ObjectReference) JdiInvoke.invokeNoArg(attachment.sessionInstance(), thread,
                        DroolsInternals.GET_AGENDA_METHOD);
        ObjectReference groupsManager =
                (ObjectReference) JdiInvoke.invokeNoArg(agenda, thread, DroolsInternals.GET_AGENDA_GROUPS_MANAGER_METHOD);
        Value groupsArrayValue =
                JdiInvoke.invokeNoArg(groupsManager, thread, DroolsInternals.GET_AGENDA_GROUPS_METHOD);
        List<Value> groups = ((com.sun.jdi.ArrayReference) groupsArrayValue).getValues();

        List<PendingActivation> result = new ArrayList<>();
        for (Value groupValue : groups) {
            ObjectReference group = (ObjectReference) groupValue;
            for (Value itemValue : collectionOf(group, DroolsInternals.GET_ACTIVATIONS_METHOD, thread)) {
                result.addAll(readActivationsOf((ObjectReference) itemValue, thread));
            }
        }
        return result;
    }

    private List<PendingActivation> readActivationsOf(ObjectReference ruleAgendaItem, ThreadReference thread) {
        ObjectReference executor =
                (ObjectReference) JdiInvoke.invokeNoArg(ruleAgendaItem, thread, DroolsInternals.GET_RULE_EXECUTOR_METHOD);
        ObjectReference activeMatches =
                (ObjectReference) JdiInvoke.invokeNoArg(executor, thread, DroolsInternals.GET_ACTIVE_MATCHES_METHOD);

        List<PendingActivation> result = new ArrayList<>();
        Value node = JdiInvoke.invokeNoArg(activeMatches, thread, DroolsInternals.GET_FIRST_METHOD);
        while (node instanceof ObjectReference tuple) {
            result.add(toPendingActivation(tuple, thread));
            node = JdiInvoke.invokeNoArg(tuple, thread, DroolsInternals.GET_NEXT_METHOD);
        }
        return result;
    }

    private PendingActivation toPendingActivation(ObjectReference tuple, ThreadReference thread) {
        ObjectReference rule = (ObjectReference) JdiInvoke.invokeNoArg(tuple, thread, DroolsInternals.GET_RULE_METHOD);
        String ruleName = stringOf(JdiInvoke.invokeNoArg(rule, thread, DroolsInternals.GET_NAME_METHOD));
        int salience = intOf(JdiInvoke.invokeNoArg(tuple, thread, DroolsInternals.GET_SALIENCE_METHOD));
        ObjectReference objects =
                (ObjectReference) JdiInvoke.invokeNoArg(tuple, thread, DroolsInternals.GET_OBJECTS_METHOD);
        List<String> matchedFacts = collectionOf(objects, thread).stream()
                .map(value -> ValueRendering.render(value, thread))
                .toList();
        return new PendingActivation(ruleName, salience, matchedFacts);
    }

    // -------------------------------------------------------------------- writes (T-10)

    @Override
    public Optional<FactSnapshot> insert(String expression) {
        LiteralExpression.Parsed parsed = LiteralExpression.parse(expression);
        return attachment.park(effectiveBound(JdiAttachment.DEFAULT_PARK_TIMEOUT), thread -> doInsert(thread, parsed));
    }

    private Optional<FactSnapshot> doInsert(ThreadReference thread, LiteralExpression.Parsed parsed) {
        ObjectReference factType = requireFactType(thread, parsed.typeName());
        ObjectReference instance = construct(thread, factType, parsed);
        JdiInvoke.invoke(attachment.sessionInstance(), thread, DroolsInternals.INSERT_METHOD, 1, List.of(instance));
        return Optional.of(toSnapshot(instance, thread));
    }

    @Override
    public Optional<FactSnapshot> update(FactRef ref, String expression) {
        requireCurrentGeneration(ref);
        LiteralExpression.Parsed parsed = LiteralExpression.parse(expression);
        return attachment.park(effectiveBound(JdiAttachment.DEFAULT_PARK_TIMEOUT), thread -> doUpdate(thread, ref, parsed));
    }

    private Optional<FactSnapshot> doUpdate(ThreadReference thread, FactRef ref, LiteralExpression.Parsed parsed) {
        ObjectReference current = requireLiveFact(thread, ref);
        String currentTypeName = simpleNameOf(current.referenceType().name());
        if (!currentTypeName.equals(parsed.typeName())) {
            throw new EngineRefusedException("an update may not change a fact's type (found "
                    + currentTypeName + ", got " + parsed.typeName() + ") - use delete then insert instead");
        }
        ObjectReference factType = requireFactType(thread, parsed.typeName());
        ObjectReference updated = construct(thread, factType, parsed);
        if (fieldsEqual(current, updated, thread)) {
            return Optional.empty();
        }
        Value handle = factHandleOf(current, thread);
        JdiInvoke.invoke(attachment.sessionInstance(), thread, DroolsInternals.UPDATE_METHOD, 2,
                List.of(handle, updated));
        return Optional.of(toSnapshot(updated, thread));
    }

    private boolean fieldsEqual(ObjectReference left, ObjectReference right, ThreadReference thread) {
        var leftFields = WorkingMemoryReader.readAllFields(left);
        var rightFields = WorkingMemoryReader.readAllFields(right);
        if (leftFields.size() != rightFields.size()) {
            return false;
        }
        for (var entry : leftFields.entrySet()) {
            Value rightValue = rightFields.get(right.referenceType().fieldByName(entry.getKey().name()));
            String leftRendered = ValueRendering.render(entry.getValue(), thread);
            String rightRendered = ValueRendering.render(rightValue, thread);
            if (!leftRendered.equals(rightRendered)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public boolean delete(FactRef ref) {
        requireCurrentGeneration(ref);
        return attachment.park(effectiveBound(JdiAttachment.DEFAULT_PARK_TIMEOUT), thread -> doDelete(thread, ref));
    }

    private boolean doDelete(ThreadReference thread, FactRef ref) {
        OptionalLong uniqueId = factIds.uniqueIdFor(ref.id());
        if (uniqueId.isEmpty()) {
            return false;
        }
        ObjectReference fact = findFactByUniqueId(thread, uniqueId.getAsLong());
        if (fact == null) {
            return false;
        }
        Value handle = factHandleOf(fact, thread);
        JdiInvoke.invoke(attachment.sessionInstance(), thread, DroolsInternals.DELETE_METHOD, 1, List.of(handle));
        return true;
    }

    @Override
    public Optional<String> setGlobal(String name, String expression) {
        LiteralExpression.LiteralValue literal = LiteralExpression.parseBareLiteral(expression);
        return attachment.park(effectiveBound(JdiAttachment.DEFAULT_PARK_TIMEOUT), thread -> doSetGlobal(thread, name, literal));
    }

    private Optional<String> doSetGlobal(ThreadReference thread, String name, LiteralExpression.LiteralValue literal) {
        String declaredType = declaredGlobalType(thread, name);
        if (declaredType == null) {
            throw new EngineRefusedException("no declared global named " + name);
        }
        Value value = coerce(literal, declaredType, thread);
        // Arrays.asList, not List.of: value is null for a literal null, and List.of rejects it.
        JdiInvoke.invoke(attachment.sessionInstance(), thread, DroolsInternals.SET_GLOBAL_METHOD, 2,
                java.util.Arrays.asList(attachment.virtualMachine().mirrorOf(name), value));
        Value current = JdiInvoke.invoke(globalsOf(thread), thread, DroolsInternals.GLOBALS_GET_METHOD, 1,
                List.of(attachment.virtualMachine().mirrorOf(name)));
        return Optional.of(ValueRendering.render(current, thread));
    }

    private ObjectReference globalsOf(ThreadReference thread) {
        return (ObjectReference) JdiInvoke.invokeNoArg(attachment.sessionInstance(), thread,
                DroolsInternals.GET_GLOBALS_METHOD);
    }

    private @Nullable String declaredGlobalType(ThreadReference thread, String name) {
        for (ObjectReference kiePackage : kiePackages(thread)) {
            for (Value globalValue : collectionOf(kiePackage, DroolsInternals.GET_GLOBAL_VARIABLES_METHOD, thread)) {
                ObjectReference global = (ObjectReference) globalValue;
                if (name.equals(stringOf(JdiInvoke.invokeNoArg(global, thread, DroolsInternals.GET_NAME_METHOD)))) {
                    return stringOf(JdiInvoke.invokeNoArg(global, thread, DroolsInternals.GET_TYPE_METHOD));
                }
            }
        }
        return null;
    }

    @Override
    public Optional<FireReport> fire(int bound) {
        return attachment.park(effectiveBound(JdiAttachment.DEFAULT_PARK_TIMEOUT), thread -> doFire(thread, bound));
    }

    private Optional<FireReport> doFire(ThreadReference thread, int bound) {
        Value totalFired = bound < 0
                ? JdiInvoke.invokeNoArg(attachment.sessionInstance(), thread, DroolsInternals.FIRE_ALL_RULES_METHOD)
                : JdiInvoke.invoke(attachment.sessionInstance(), thread, DroolsInternals.FIRE_ALL_RULES_METHOD, 1,
                        List.of(attachment.virtualMachine().mirrorOf(bound)));
        // T-10's own named simplification: the machinery has no remote AgendaEventListener to
        // build a per-rule breakdown from (the same reason pendingActivations() walks the agenda
        // directly rather than tracking matches) - total only, matching FireReport's own shape
        // for "nothing to report beyond the count".
        return Optional.of(new FireReport.Completed(intOf(totalFired), List.of(), false, ""));
    }

    @Override
    public Optional<FireReport> fireAgendaGroup(String group) {
        return attachment.park(effectiveBound(JdiAttachment.DEFAULT_PARK_TIMEOUT), thread -> doFireAgendaGroup(thread, group));
    }

    private Optional<FireReport> doFireAgendaGroup(ThreadReference thread, String group) {
        ObjectReference agendaGroup = findAgendaGroup(thread, group);
        if (agendaGroup == null) {
            return Optional.empty();
        }
        JdiInvoke.invokeNoArg(agendaGroup, thread, DroolsInternals.SET_FOCUS_METHOD);

        int totalFired = 0;
        // Fires one activation at a time, checking after each whether the group still has a
        // pending match - the identical discipline LocalEngine.fireGroupOnly follows, so this
        // never drains whatever the focus stack holds beneath the group once it empties.
        while (anyPendingActivationInGroup(thread, group)) {
            Value fired = JdiInvoke.invoke(attachment.sessionInstance(), thread, DroolsInternals.FIRE_ALL_RULES_METHOD,
                    1, List.of(attachment.virtualMachine().mirrorOf(1)));
            int firedCount = intOf(fired);
            if (firedCount == 0) {
                break;
            }
            totalFired += firedCount;
        }
        return Optional.of(new FireReport.Completed(totalFired, List.of(), false, ""));
    }

    private boolean anyPendingActivationInGroup(ThreadReference thread, String group) {
        return !readPendingActivationsOfGroup(thread, group).isEmpty();
    }

    private List<PendingActivation> readPendingActivationsOfGroup(ThreadReference thread, String group) {
        ObjectReference agendaGroup = findAgendaGroup(thread, group);
        if (agendaGroup == null) {
            return List.of();
        }
        List<PendingActivation> result = new ArrayList<>();
        for (Value itemValue : collectionOf(agendaGroup, DroolsInternals.GET_ACTIVATIONS_METHOD, thread)) {
            result.addAll(readActivationsOf((ObjectReference) itemValue, thread));
        }
        return result;
    }

    private @Nullable ObjectReference findAgendaGroup(ThreadReference thread, String group) {
        ObjectReference agenda = (ObjectReference) JdiInvoke.invokeNoArg(attachment.sessionInstance(), thread,
                DroolsInternals.GET_AGENDA_METHOD);
        ObjectReference groupsManager = (ObjectReference) JdiInvoke.invokeNoArg(agenda, thread,
                DroolsInternals.GET_AGENDA_GROUPS_MANAGER_METHOD);
        Value groupsArrayValue = JdiInvoke.invokeNoArg(groupsManager, thread, DroolsInternals.GET_AGENDA_GROUPS_METHOD);
        for (Value groupValue : ((com.sun.jdi.ArrayReference) groupsArrayValue).getValues()) {
            ObjectReference candidate = (ObjectReference) groupValue;
            if (group.equals(stringOf(JdiInvoke.invokeNoArg(candidate, thread, DroolsInternals.GET_NAME_METHOD)))) {
                return candidate;
            }
        }
        return null;
    }

    // -------------------------------------------------------------------- write helpers

    private ObjectReference requireFactType(ThreadReference thread, String typeName) {
        for (ObjectReference kiePackage : kiePackages(thread)) {
            for (Value factTypeValue : collectionOf(kiePackage, DroolsInternals.GET_FACT_TYPES_METHOD, thread)) {
                ObjectReference factType = (ObjectReference) factTypeValue;
                if (typeName.equals(
                        stringOf(JdiInvoke.invokeNoArg(factType, thread, DroolsInternals.GET_SIMPLE_NAME_METHOD)))) {
                    return factType;
                }
            }
        }
        throw new EngineRefusedException("no declared type named " + typeName);
    }

    private ObjectReference construct(ThreadReference thread, ObjectReference factType,
            LiteralExpression.Parsed parsed) {
        ObjectReference instance = (ObjectReference) JdiInvoke.invokeNoArg(factType, thread,
                DroolsInternals.NEW_INSTANCE_METHOD);
        for (LiteralExpression.FieldAssignment assignment : parsed.fields()) {
            Value fieldMirror = JdiInvoke.invoke(factType, thread, DroolsInternals.GET_FIELD_METHOD, 1,
                    List.of(attachment.virtualMachine().mirrorOf(assignment.name())));
            if (!(fieldMirror instanceof ObjectReference field)) {
                throw new EngineRefusedException(
                        parsed.typeName() + " has no field named " + assignment.name());
            }
            String declaredType = classSimpleName(field, thread);
            Value value = coerce(assignment.value(), declaredType, thread);
            JdiInvoke.invoke(factType, thread, DroolsInternals.SET_METHOD, 3,
                    java.util.Arrays.asList(instance, attachment.virtualMachine().mirrorOf(assignment.name()), value));
        }
        return instance;
    }

    /**
     * {@code value}'s own parameter on both {@code FactType.set(Object, String, Object)} and
     * {@code KieSession.setGlobal(String, Object)} is declared {@code Object} - and JDI does not
     * autobox ({@link JdiInvoke#box}'s own note) - so every primitive literal is boxed before
     * this method returns, never left for the invocation itself to convert.
     */
    private Value coerce(LiteralExpression.LiteralValue literal, @Nullable String declaredType,
            ThreadReference thread) {
        VirtualMachine vm = attachment.virtualMachine();
        Value raw = switch (literal) {
            case LiteralExpression.LiteralValue.NullLiteral ignored -> null;
            case LiteralExpression.LiteralValue.StringLiteral(var s) -> vm.mirrorOf(s);
            case LiteralExpression.LiteralValue.BooleanLiteral(var b) -> vm.mirrorOf(b);
            case LiteralExpression.LiteralValue.LongLiteral(var l) -> switch (String.valueOf(declaredType)) {
                case "int", "Integer" -> vm.mirrorOf((int) l);
                case "short", "Short" -> vm.mirrorOf((short) l);
                case "byte", "Byte" -> vm.mirrorOf((byte) l);
                case "double", "Double" -> vm.mirrorOf((double) l);
                case "float", "Float" -> vm.mirrorOf((float) l);
                default -> vm.mirrorOf(l);
            };
            case LiteralExpression.LiteralValue.DoubleLiteral(var d) -> "float".equals(declaredType)
                    || "Float".equals(declaredType) ? vm.mirrorOf((float) d) : vm.mirrorOf(d);
        };
        return JdiInvoke.box(vm, thread, raw);
    }

    private ObjectReference requireLiveFact(ThreadReference thread, FactRef ref) {
        OptionalLong uniqueId = factIds.uniqueIdFor(ref.id());
        if (uniqueId.isEmpty()) {
            throw new EngineRefusedException("the handle $" + ref.id() + " is unknown or has been retracted");
        }
        ObjectReference fact = findFactByUniqueId(thread, uniqueId.getAsLong());
        if (fact == null) {
            throw new EngineRefusedException("the handle $" + ref.id() + " is unknown or has been retracted");
        }
        return fact;
    }

    /**
     * The fact an update or a delete by reference acts on. Not a listing, so not bounded by the
     * listing budget, for the same reason {@link #readOneFact} is not.
     */
    private @Nullable ObjectReference findFactByUniqueId(ThreadReference thread, long uniqueId) {
        List<ObjectReference> facts = WorkingMemoryReader.readAllFactReferences(attachment.sessionInstance(), thread);
        for (ObjectReference fact : facts) {
            if (fact.uniqueID() == uniqueId) {
                return fact;
            }
        }
        return null;
    }

    private Value factHandleOf(ObjectReference fact, ThreadReference thread) {
        return JdiInvoke.invoke(attachment.sessionInstance(), thread, DroolsInternals.GET_FACT_HANDLE_METHOD, 1,
                List.of(fact));
    }

    private void requireCurrentGeneration(FactRef ref) {
        if (ref.engineGeneration() != attachment.generation()) {
            throw new EngineStaleReferenceException(
                    "$" + ref.id() + " is from a generation this engine no longer holds");
        }
    }

    // -------------------------------------------------------------------- shared navigation

    private List<ObjectReference> kiePackages(ThreadReference thread) {
        ObjectReference kieBase =
                (ObjectReference) JdiInvoke.invokeNoArg(attachment.sessionInstance(), thread,
                        DroolsInternals.GET_KIE_BASE_METHOD);
        return collectionOf(kieBase, DroolsInternals.GET_KIE_PACKAGES_METHOD, thread).stream()
                .map(value -> (ObjectReference) value)
                .toList();
    }

    private static List<Value> collectionOf(ObjectReference target, String methodName, ThreadReference thread) {
        ObjectReference collection = (ObjectReference) JdiInvoke.invokeNoArg(target, thread, methodName);
        return collectionOf(collection, thread);
    }

    private static List<Value> collectionOf(ObjectReference collection, ThreadReference thread) {
        return JdiInvoke.collectionElements(collection, thread);
    }

    private static String stringOf(Value value) {
        return value instanceof StringReference stringReference ? stringReference.value() : String.valueOf(value);
    }

    private static int intOf(Value value) {
        return ((IntegerValue) value).value();
    }

    private static boolean boolOf(Value value) {
        return ((BooleanValue) value).value();
    }

    static String simpleNameOf(String fullyQualifiedName) {
        int dot = fullyQualifiedName.lastIndexOf('.');
        return dot < 0 ? fullyQualifiedName : fullyQualifiedName.substring(dot + 1);
    }

    /**
     * {@code M24 T-2}: routes to {@link JdiAttachment#requestCancellation()} - the connector-side
     * half of {@code Shell.haltFiring()}'s new attached path. Not gated by {@link #declared}: a
     * cancellation is not a capability an attachment offers or withholds, it is always safe to
     * ask for, and a park with nothing waiting simply discards it, exactly as {@link
     * JdiAttachment#requestCancellation()}'s own Javadoc says.
     */
    @Override
    public void cancel() {
        attachment.requestCancellation();
    }

    /**
     * {@code M24 T-8} unblocked {@code Phase.BEFORE}: {@code d-after-first}'s own refusal is
     * gone, cleared by {@code StartOperationInvocationSpikeIT}'s measurement - 50 rounds of
     * construct-insert-fire at {@code startOperation}'s own exit ({@code opCounter >= 1},
     * genuinely nested on the thread still inside the bracket this trigger caught), zero lost or
     * torn state. Both phases now reach {@link JdiAttachment#awaitBoundary} identically.
     *
     * <p>{@code deadline} is used directly, never read through {@link #effectiveBound} - unlike
     * every other primitive here, this one's own deadline <em>is</em> the primitive's own
     * argument, not an incidental parking detail the ambient {@link WaitDeadline} exists to
     * override; the caller resolves {@code --wait} once and passes the answer straight in.
     */
    @Override
    public AwaitResult await(OperationBoundary trigger, Duration deadline) {
        return attachment.awaitBoundary(trigger, deadline);
    }

    @Override
    public void resume() {
        attachment.resumeHeld();
    }

    @Override
    public void close() {
        attachment.close();
    }
}
