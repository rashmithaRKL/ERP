package lk.dexlanka.erp.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * V42: the subscription modules, read once from {@code entitlements/modules.json} on the classpath. The web app imports
 * the same file at build time, so the page and API mapping of every module is defined in exactly one place.
 *
 * <p>A request path belongs to the first module (in file order) with a matching {@code api} pattern and no matching
 * {@code except} pattern; any other path belongs to the core, which every plan includes.
 */
@Component
public class ModuleCatalog {
    public static final String CORE = "CORE";
    static final String RESOURCE = "entitlements/modules.json";

    /** One module of the catalog. {@code pages} are web routes; {@code api} and {@code except} are path patterns. */
    public record Module(
            String code,
            String label,
            String description,
            boolean core,
            List<String> pages,
            List<String> api,
            List<String> except,
            List<String> state) {}

    private record Compiled(Module module, List<PathPattern> api, List<PathPattern> except) {}

    private final List<Compiled> gated;
    private final Map<String, String> stateModules;
    private final List<String> pages;

    @Autowired
    ModuleCatalog(ObjectMapper json) {
        this(load(json));
    }

    private ModuleCatalog(List<Module> modules) {
        var parser = new PathPatternParser();
        var codes = new java.util.HashSet<String>();
        var compiled = new ArrayList<Compiled>();
        var state = new LinkedHashMap<String, String>();
        for (var m : modules) {
            if (!m.code().matches("[A-Z][A-Z0-9_]{1,39}") || !codes.add(m.code()))
                throw new IllegalStateException("Invalid or duplicate module code in " + RESOURCE + ": " + m.code());
            if (m.core() != CORE.equals(m.code()))
                throw new IllegalStateException(RESOURCE + ": only the CORE module is core");
            if (m.core()) continue;
            for (String section : m.state()) {
                if (state.putIfAbsent(section, m.code()) != null)
                    throw new IllegalStateException("Duplicate subscription state section " + section);
            }
            compiled.add(new Compiled(
                    m,
                    m.api().stream().map(parser::parse).toList(),
                    m.except().stream().map(parser::parse).toList()));
        }
        if (!codes.contains(CORE)) throw new IllegalStateException(RESOURCE + " must define the CORE module");
        this.gated = List.copyOf(compiled);
        this.stateModules = Map.copyOf(state);
        this.pages =
                modules.stream().flatMap(m -> m.pages().stream()).distinct().toList();
    }

    private static List<Module> load(ObjectMapper json) {
        try (var in = new ClassPathResource(RESOURCE).getInputStream()) {
            var root = json.readTree(in).get("modules");
            var result = new ArrayList<Module>();
            for (var node : root) result.add(json.treeToValue(node, Module.class));
            return result;
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the module catalog " + RESOURCE, e);
        }
    }

    /** The codes of the optional modules (everything a plan can include). */
    public Set<String> optionalCodes() {
        return gated.stream()
                .map(c -> c.module().code())
                .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
    }

    /** The tenant app's page routes across all modules, including the core. */
    public List<String> pages() {
        return pages;
    }

    /** The optional module a request path needs, or empty for a core path. */
    public Optional<Module> moduleFor(String path) {
        var container = PathContainer.parsePath(path);
        for (var c : gated) {
            if (c.api().stream().noneMatch(p -> p.matches(container))) continue;
            if (c.except().stream().anyMatch(p -> p.matches(container))) return Optional.empty();
            return Optional.of(c.module());
        }
        return Optional.empty();
    }

    /** The optional module required for a workspace snapshot key, or null for core. */
    public String stateModule(String key) {
        return stateModules.get(key);
    }
}
