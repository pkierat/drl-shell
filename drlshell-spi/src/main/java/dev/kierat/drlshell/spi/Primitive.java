package dev.kierat.drlshell.spi;

/**
 * The capability vocabulary: one value per {@link Engine} primitive, so "what can this attachment
 * do" is a question about data ({@link Engine#supports(Primitive)}), never about calling an
 * operation to find out. {@code /help}'s availability marking is built on exactly this - it marks every
 * command's availability from a {@code supports} call alone, never from invoking the primitive
 * behind it.
 *
 * <p>One constant per {@link Engine} method other than {@code supports} itself. Adding a
 * primitive later means adding both a {@code default}-declining method and its constant here, in
 * the same change - the two are meant to be inseparable.
 */
public enum Primitive {

    /** {@link Engine#describe()}. */
    DESCRIBE,
    /** {@link Engine#types()}. */
    TYPES,
    /** {@link Engine#facts(String)}. */
    FACTS,
    /** {@link Engine#fact(FactRef)}. */
    FACT,
    /** {@link Engine#rules()}. */
    RULES,
    /** {@link Engine#queries()}. */
    QUERIES,
    /** {@link Engine#globals()}. */
    GLOBALS,
    /** {@link Engine#runQuery(String, java.util.List)}. */
    RUN_QUERY,
    /** {@link Engine#pendingActivations()}. */
    PENDING_ACTIVATIONS,
    /** {@link Engine#sourceOf(int)}. */
    SOURCE_OF,
    /** {@link Engine#insert(String)}. */
    INSERT,
    /** {@link Engine#update(FactRef, String)}. */
    UPDATE,
    /** {@link Engine#delete(FactRef)}. */
    DELETE,
    /** {@link Engine#fire(int)}. */
    FIRE,
    /** {@link Engine#fireAgendaGroup(String)}. */
    FIRE_AGENDA_GROUP,
    /** {@link Engine#install(int, String)}. */
    INSTALL,
    /** {@link Engine#remove(int)}. */
    REMOVE,
    /** {@link Engine#setGlobal(String, String)}. */
    SET_GLOBAL,
    /**
     * {@link Engine#await(OperationBoundary, java.time.Duration)}. {@code resume()} has no
     * constant of its own - the same reason {@code close()} never got one: it is a lifecycle
     * pairing with {@code await}, not a capability an author could invoke on its own or a
     * connector could decline independently.
     */
    AWAIT
}
