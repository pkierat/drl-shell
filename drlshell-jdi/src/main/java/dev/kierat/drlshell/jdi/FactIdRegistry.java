package dev.kierat.drlshell.jdi;

import java.util.HashMap;
import java.util.Map;
import java.util.OptionalLong;

/**
 * {@code d-ids}' own foundation, minimal for {@code T-6} and extended by {@code T-7}: a {@code
 * $N} is an object identity in the target, so this class mints one shell-facing {@code int} id
 * per fact {@link com.sun.jdi.ObjectReference#uniqueID()} it has ever seen - monotonic, never
 * reused, exactly the property a local {@code FactHandleRegistry} already provides for a real
 * {@code FactHandle}. {@code T-7} is what layers the generation check ({@code
 * EngineStaleReferenceException} for an id minted under a generation this attachment no longer
 * holds) on top of the plain lookup this class offers today.
 */
final class FactIdRegistry {

    private final Map<Long, Integer> idByUniqueId = new HashMap<>();
    private final Map<Integer, Long> uniqueIdById = new HashMap<>();
    private int nextId = 1;

    /** The shell-facing id for {@code uniqueId}, minting one on first sight. */
    synchronized int idFor(long uniqueId) {
        Integer existing = idByUniqueId.get(uniqueId);
        if (existing != null) {
            return existing;
        }
        int id = nextId++;
        idByUniqueId.put(uniqueId, id);
        uniqueIdById.put(id, uniqueId);
        return id;
    }

    /** The target's own object identity for a previously-minted {@code id}, if one was ever minted. */
    synchronized OptionalLong uniqueIdFor(int id) {
        Long uniqueId = uniqueIdById.get(id);
        return uniqueId == null ? OptionalLong.empty() : OptionalLong.of(uniqueId);
    }
}
