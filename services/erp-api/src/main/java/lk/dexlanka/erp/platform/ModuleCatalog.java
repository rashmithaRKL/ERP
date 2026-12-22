package lk.dexlanka.erp.platform;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
 * <p>A request path belongs to the first optional module (in file order) with a matching {@code api} pattern and no
 * matching {@code except} pattern (V113: an excepted path is checked against the next modules); any other path belongs
 * to the core, which every workspace includes. The core's own {@code api} list declares the routes that are part of the
 * base on purpose, so a route that belongs nowhere can be found by a test. V113 (MB-0h) adds {@code requires}: the
 * optional modules a module needs, checked whenever a module set is saved.
 */
@Component
public class ModuleCatalog {
    public static final String CORE = "CORE";
    static final String RESOURCE = "entitlements/modules.json";

    /**
     * One module of the catalog. {@code group} is a display heading (V113); {@code pages} are web routes; {@code api}
     * and {@code except} are path patterns.
     */
    public record Module(
            String code,
            String label,
            String description,
            String group,
            boolean core,
            List<String> requires,
            List<String> pages,
            List<String> api,
            List<String> except,
            List<String> state) {
        public Module {
            group = group == null ? "Other" : group;
            requires = requires == null ? List.of() : List.copyOf(requires);
            pages = pages == null ? List.of() : List.copyOf(pages);
            api = api == null ? List.of() : List.copyOf(api);
            except = except == null ? List.of() : List.copyOf(except);
            state = state == null ? List.of() : List.copyOf(state);
        }
    }

    /** A module of a set whose required module is not in the set. */
    public record Missing(String module, String requires) {}

    private record Compiled(Module module, List<PathPattern> api, List<PathPattern> except) {}

    private final List<Module> modules;
    private final List<Compiled> gated;
    private final List<PathPattern> core;
    private final Map<String, String> stateModules;
    private final List<String> pages;

    @Autowired
    ModuleCatalog(ObjectMapper json) {
        this(load(json));
    }

    private ModuleCatalog(List<Module> modules) {
        var parser = new PathPatternParser();
        var codes = new HashSet<String>();
        var compiled = new ArrayList<Compiled>();
        var state = new LinkedHashMap<String, String>();
        List<PathPattern> corePatterns = List.of();
        for (var m : modules) {
            if (!m.code().matches("[A-Z][A-Z0-9_]{1,39}") || !codes.add(m.code()))
                throw new IllegalStateException("Invalid or duplicate module code in " + RESOURCE + ": " + m.code());
            if (m.core() != CORE.equals(m.code()))
                throw new IllegalStateException(RESOURCE + ": only the CORE module is core");
            if (m.core()) {
                if (!m.except().isEmpty()
                        || !m.state().isEmpty()
                        || !m.requires().isEmpty())
                    throw new IllegalStateException(RESOURCE + ": the CORE module has no except, state or requires");
                corePatterns = m.api().stream().map(parser::parse).toList();
                continue;
            }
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
        this.modules = List.copyOf(modules);
        this.gated = List.copyOf(compiled);
        this.core = corePatterns;
        this.stateModules = Map.copyOf(state);
        this.pages =
                modules.stream().flatMap(m -> m.pages().stream()).distinct().toList();
        checkRequirements();
    }

    /** Every requirement names another optional module, and no module needs itself, directly or not. */
    private void checkRequirements() {
        var optional = optionalCodes();
        for (var c : gated) {
            for (String needed : c.module().requires()) {
                if (!optional.contains(needed) || needed.equals(c.module().code()))
                    throw new IllegalStateException(
                            RESOURCE + ": " + c.module().code() + " requires an unknown or invalid module " + needed);
            }
        }
        for (String code : optional) {
            var seen = new HashSet<String>();
            var todo = new ArrayList<>(module(code).orElseThrow().requires());
            while (!todo.isEmpty()) {
                String next = todo.removeLast();
                if (next.equals(code))
                    throw new IllegalStateException(RESOURCE + ": " + code + " requires itself through " + seen);
                if (seen.add(next)) todo.addAll(module(next).orElseThrow().requires());
            }
        }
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

    /** Every module, the core first, in catalog order. */
    public List<Module> modules() {
        return modules;
    }

    /** A module by code (the core included). */
    public Optional<Module> module(String code) {
        return modules.stream().filter(m -> m.code().equals(code)).findFirst();
    }

    /** The label of a module, or its code when the catalog does not know it. */
    public String label(String code) {
        return module(code).map(Module::label).orElse(code);
    }

    /** The codes of the optional modules (everything a plan can include). */
    public Set<String> optionalCodes() {
        return gated.stream().map(c -> c.module().code()).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** The optional modules that list {@code code} in their {@code requires}, in catalog order. */
    public List<String> requiredBy(String code) {
        return gated.stream()
                .map(Compiled::module)
                .filter(m -> m.requires().contains(code))
                .map(Module::code)
                .toList();
    }

    /** {@code codes} in catalog order (unknown codes dropped). */
    public List<String> ordered(Collection<String> codes) {
        return optionalCodes().stream().filter(codes::contains).toList();
    }

    /** The requirements a set of optional modules leaves out, in catalog order; empty when the set is consistent. */
    public List<Missing> missingRequirements(Collection<String> codes) {
        var result = new ArrayList<Missing>();
        for (var c : gated) {
            if (!codes.contains(c.module().code())) continue;
            for (String needed : c.module().requires())
                if (!codes.contains(needed)) result.add(new Missing(c.module().code(), needed));
        }
        return result;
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
            if (c.except().stream().anyMatch(p -> p.matches(container))) continue;
            return Optional.of(c.module());
        }
        return Optional.empty();
    }

    /**
     * The optional modules whose patterns claim {@code path} (more than one means the catalog is ambiguous), for the
     * route coverage test.
     */
    public List<String> claimants(String path) {
        var container = PathContainer.parsePath(path);
        return gated.stream()
                .filter(c -> c.api().stream().anyMatch(p -> p.matches(container)))
                .filter(c -> c.except().stream().noneMatch(p -> p.matches(container)))
                .map(c -> c.module().code())
                .toList();
    }

    /** Whether {@code path} belongs to an optional module or is declared in the core's {@code api} list. */
    public boolean declared(String path) {
        if (moduleFor(path).isPresent()) return true;
        var container = PathContainer.parsePath(path);
        return core.stream().anyMatch(p -> p.matches(container));
    }

    /** The optional module required for a workspace snapshot key, or null for core. */
    public String stateModule(String key) {
        return stateModules.get(key);
    }
}
