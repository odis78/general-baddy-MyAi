package app.buddy.assistant.gt;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

public final class ComponentSpec {
    public final String id;
    public final String title;
    public final String category;
    public final String detail;
    public final EvidenceStatus evidence;
    public final Set<String> dependencies;
    public final boolean controllable;
    public final String endpoint;

    public ComponentSpec(String id, String title, String category, String detail,
                         EvidenceStatus evidence, Set<String> dependencies,
                         boolean controllable, String endpoint) {
        if (id == null || id.trim().isEmpty()) throw new IllegalArgumentException("id required");
        if (dependencies == null) throw new IllegalArgumentException("dependencies required");
        this.id = id;
        this.title = title == null ? "" : title;
        this.category = category == null ? "" : category;
        this.detail = detail == null ? "" : detail;
        this.evidence = evidence == null ? EvidenceStatus.UNVERIFIED : evidence;
        this.dependencies = Collections.unmodifiableSet(new LinkedHashSet<>(dependencies));
        this.controllable = controllable;
        this.endpoint = endpoint;
    }
}
