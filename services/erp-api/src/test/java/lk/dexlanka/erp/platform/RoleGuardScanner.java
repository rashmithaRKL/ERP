package lk.dexlanka.erp.platform;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * MB-7a: finds the role checks a request handler reaches, by reading the API sources (no Spring context). Starting from
 * the controller method, it follows calls into injected services, same-class helpers and static calls, breadth first,
 * and stops at the first call depth that holds a check. A check is {@code actor.allow(...)} (roles resolved from
 * literals and constants), {@code ApprovalPolicyService.requireApproverRole(...)} or
 * {@code approverDecision(...).requireApprover(...)} (the document type's approval policy). Other role logic it meets
 * on the way ({@code a.role()} comparisons) is reported as a note, not as a check.
 *
 * <p>The result describes today's code for the permission catalogue; it is not an authorization decision. Checks
 * found on alternative branches are all listed: {@link Guard#conditional()} says the handler's roles depend on the
 * request or the record. A check (or the call leading to it) that is the body of an {@code if}, {@code else} or switch
 * case carries that condition in {@link Check#when()}: the check does not apply to every request.
 */
final class RoleGuardScanner {
    /** How deep the call graph is followed below the handler (the handler body is depth 0). */
    static final int MAX_DEPTH = 5;

    /**
     * One role check. {@code at} is {@code Class#method}; {@code roles} excludes ADMIN (who passes every check);
     * {@code when} is the branch condition it sits under ({@code machineId == null}, {@code else}, {@code case X}), or
     * null when it applies to every request.
     */
    record Check(String kind, String at, List<String> roles, String detail, String when) {
        static final String ROLES = "roles";
        static final String ADMIN_ONLY = "admin-only";
        static final String APPROVAL_POLICY = "approval-policy";
        static final String UNRESOLVED = "unresolved";

        Check(String kind, String at, List<String> roles, String detail) {
            this(kind, at, roles, detail, null);
        }

        Check under(String condition) {
            return when != null || condition == null ? this : new Check(kind, at, roles, detail, condition);
        }
    }

    /** The checks found for one handler: the depth they were found at, and role logic notes met on the way. */
    record Guard(int depth, List<Check> checks, List<String> notes) {
        boolean found() {
            return !checks.isEmpty();
        }

        /**
         * More than one distinct role set, or a check on a branch: the roles depend on the action, the record or the
         * request.
         */
        boolean conditional() {
            return branched()
                    || checks.stream().map(c -> c.kind() + c.roles()).distinct().count() > 1;
        }

        /** A check sits under a branch condition, so some requests pass no check at all. */
        boolean branched() {
            return checks.stream().anyMatch(c -> c.when() != null);
        }

        /** The branch conditions of the checks, in order. */
        List<String> conditions() {
            return checks.stream()
                    .map(Check::when)
                    .filter(java.util.Objects::nonNull)
                    .distinct()
                    .toList();
        }

        /** Every role some check lets through, ADMIN included (null when a check could not be resolved). */
        Set<String> roles() {
            var out = new TreeSet<String>();
            out.add("ADMIN");
            for (var c : checks) {
                if (c.kind().equals(Check.UNRESOLVED)) return null;
                out.addAll(c.roles());
            }
            return out;
        }
    }

    private record Method(String name, int start, int bodyStart, int bodyEnd) {}

    private static final class Source {
        final String fqn;
        final String simpleName;
        final String original;
        final String code;
        final Map<String, List<Method>> methods = new HashMap<>();
        final Map<String, Set<String>> variables = new HashMap<>();
        final Map<String, String> imports = new HashMap<>();
        final Map<String, String> staticImports = new HashMap<>();

        Source(String fqn, String original) {
            this.fqn = fqn;
            this.simpleName = fqn.substring(fqn.lastIndexOf('.') + 1);
            this.original = original;
            this.code = strip(original);
        }
    }

    private static final Set<String> NOT_A_TYPE = Set.of(
            "new",
            "return",
            "throw",
            "else",
            "case",
            "yield",
            "record",
            "class",
            "interface",
            "enum",
            "extends",
            "implements",
            "assert",
            "instanceof",
            "package",
            "import");
    private static final Set<String> NOT_A_METHOD =
            Set.of("if", "for", "while", "switch", "catch", "synchronized", "try", "return", "super", "this", "do");
    /** Calls that are checks themselves (never followed into). */
    private static final Set<String> CHECK_CALLS =
            Set.of("allow", "requireApproverRole", "requireApprover", "approverDecision");

    private static final Pattern IDENTIFIER_CALL = Pattern.compile("\\b([A-Za-z_]\\w*)\\s*\\(");
    private static final Pattern QUALIFIED_CALL =
            Pattern.compile("\\b([A-Za-z_]\\w*)\\s*\\.\\s*([A-Za-z_]\\w*)\\s*\\(");
    private static final Pattern VARIABLE =
            Pattern.compile("(?<![\\w.])([A-Z]\\w*)(?:<[^;=(){}]*>)?(?:\\[\\])?\\s+([a-z]\\w*)\\s*(?=[;=,)])");
    private static final Pattern IMPORT = Pattern.compile("(?m)^import\\s+([\\w.]+)\\.([A-Z]\\w*)\\s*;");
    private static final Pattern STATIC_IMPORT = Pattern.compile("(?m)^import\\s+static\\s+([\\w.]+)\\.(\\w+)\\s*;");
    private static final Pattern ALLOW = Pattern.compile("\\b\\w+\\s*\\.\\s*allow\\s*\\(");
    private static final Pattern APPROVER_ROLE = Pattern.compile("\\brequireApproverRole\\s*\\(");
    private static final Pattern APPROVER_DECISION = Pattern.compile("\\bapproverDecision\\s*\\(");
    private static final Pattern ROLE_LOGIC =
            Pattern.compile("\\.role\\(\\)|\\bmayApprove\\s*\\(|\\broleMayApprove\\s*\\(");

    private final Map<String, Source> byFqn = new HashMap<>();
    private final Map<String, List<Source>> bySimpleName = new HashMap<>();
    private final Function<String, List<String>> approvalRoles;

    /**
     * @param root the main source root ({@code src/main/java})
     * @param approvalRoles a document type's default approver roles (ADMIN excluded)
     */
    RoleGuardScanner(Path root, Function<String, List<String>> approvalRoles) {
        this.approvalRoles = approvalRoles;
        try (var files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String relative = root.relativize(file).toString().replace('\\', '/');
                String fqn = relative.substring(0, relative.length() - ".java".length())
                        .replace('/', '.');
                var source = new Source(fqn, Files.readString(file));
                index(source);
                byFqn.put(fqn, source);
                bySimpleName
                        .computeIfAbsent(source.simpleName, k -> new ArrayList<>())
                        .add(source);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The checks reached from {@code controller#method} (every overload of that name). */
    Guard scan(Class<?> controller, String method) {
        var source = byFqn.get(topLevel(controller).getName());
        if (source == null) throw new IllegalStateException("No source for " + controller.getName());
        var start = source.methods.getOrDefault(method, List.of());
        if (start.isEmpty()) throw new IllegalStateException("No method " + method + " in " + source.fqn);

        record Visit(Source source, Method method, String when) {}
        var visited = new HashSet<String>();
        List<Visit> level = new ArrayList<>();
        for (var m : start) level.add(new Visit(source, m, null));
        var notes = new LinkedHashSet<String>();
        for (int depth = 0; depth <= MAX_DEPTH && !level.isEmpty(); depth++) {
            var checks = new ArrayList<Check>();
            var next = new ArrayList<Visit>();
            for (var v : level) {
                if (!visited.add(v.source().fqn + "#" + v.method().start())) continue;
                String at = v.source().simpleName + "#" + v.method().name();
                for (var c : checks(v.source(), v.method(), at)) checks.add(c.under(v.when()));
                if (ROLE_LOGIC.matcher(body(v.source(), v.method())).find()) notes.add(at);
                for (var callee : callees(v.source(), v.method()))
                    next.add(new Visit(callee.source(), callee.method(), v.when() != null ? v.when() : callee.when()));
            }
            if (!checks.isEmpty()) {
                var distinct = new ArrayList<>(new LinkedHashSet<>(checks));
                return new Guard(depth, List.copyOf(distinct), List.copyOf(notes));
            }
            level = next;
        }
        return new Guard(-1, List.of(), List.copyOf(notes));
    }

    // ------------------------------------------------------------------ checks

    private List<Check> checks(Source src, Method m, String at) {
        var out = new ArrayList<Check>();
        String body = body(src, m);
        int offset = m.bodyStart();
        var allow = ALLOW.matcher(body);
        while (allow.find()) {
            int open = offset + allow.end() - 1;
            String args = src.original.substring(open + 1, close(src.code, open));
            out.add(allowCheck(src, args.strip(), at).under(branch(src, m, offset + allow.start())));
        }
        var role = APPROVER_ROLE.matcher(body);
        while (role.find()) {
            int open = offset + role.end() - 1;
            if (isDeclaration(src, open)) continue;
            var args = arguments(src.original.substring(open + 1, close(src.code, open)));
            out.add(policyCheck(src, args.size() > 1 ? args.get(1) : "", at)
                    .under(branch(src, m, offset + role.start())));
        }
        var decision = APPROVER_DECISION.matcher(body);
        while (decision.find()) {
            int open = offset + decision.end() - 1;
            if (isDeclaration(src, open)) continue;
            int end = close(src.code, open);
            int statementEnd = src.code.indexOf(';', end);
            if (statementEnd < 0
                    || !src.code.substring(end, statementEnd).matches("(?s)\\s*\\.\\s*requireApprover\\s*\\(.*"))
                continue;
            var args = arguments(src.original.substring(open + 1, end));
            out.add(policyCheck(src, args.size() > 1 ? args.get(1) : "", at)
                    .under(branch(src, m, offset + decision.start())));
        }
        return out;
    }

    // ------------------------------------------------------------------ branches

    private static final Pattern IF_HEADER =
            Pattern.compile("(?s)^\\s*(?:else\\s+)?if\\s*\\((.*)\\)\\s*(?:\\w+\\s*\\.\\s*)*$");
    private static final Pattern ELSE_HEADER = Pattern.compile("(?s)^\\s*else\\s*(?:\\w+\\s*\\.\\s*)*$");
    private static final Pattern CASE_HEADER =
            Pattern.compile("(?s)^\\s*(case\\s+.+?|default)\\s*(?:->|:)\\s*(?:\\w+\\s*\\.\\s*)*$");

    /**
     * The branch condition a call at {@code at} sits under: its statement is the brace-less body of an {@code if},
     * {@code else} or switch case, or it opens the braced block of one. Null for anything else (a plain statement, a
     * {@code try}, a lambda, the method body). Deeper nesting and early returns are not followed.
     */
    private static String branch(Source src, Method m, int at) {
        int start = statementStart(src.code, m.bodyStart(), at);
        String when = condition(src, start, at);
        if (when != null || !src.code.substring(start, at).isBlank() || start <= m.bodyStart()) return when;
        int open = start - 1;
        if (src.code.charAt(open) != '{') return null;
        return condition(src, statementStart(src.code, m.bodyStart(), open), open);
    }

    /** The index just after the previous {@code ;}, <code>{</code> or <code>}</code> outside parentheses. */
    private static int statementStart(String code, int from, int at) {
        int depth = 0;
        for (int i = at - 1; i >= from; i--) {
            char c = code.charAt(i);
            if (c == ')') depth++;
            else if (c == '(' && depth > 0) depth--;
            else if (depth == 0 && (c == ';' || c == '{' || c == '}')) return i + 1;
        }
        return from;
    }

    private static String condition(Source src, int start, int end) {
        String prefix = src.code.substring(start, end);
        var header = IF_HEADER.matcher(prefix);
        if (header.matches())
            return src.original
                    .substring(start + header.start(1), start + header.end(1))
                    .strip()
                    .replaceAll("\\s+", " ");
        if (ELSE_HEADER.matcher(prefix).matches()) return "else";
        var arm = CASE_HEADER.matcher(prefix);
        if (arm.matches())
            return src.original
                    .substring(start + arm.start(1), start + arm.end(1))
                    .strip()
                    .replaceAll("\\s+", " ");
        return null;
    }

    private Check allowCheck(Source src, String args, String at) {
        if (args.isEmpty()) return new Check(Check.ADMIN_ONLY, at, List.of(), "allow()");
        var roles = new TreeSet<String>();
        for (String arg : arguments(args)) {
            var resolved = resolve(src, arg);
            if (resolved == null) return new Check(Check.UNRESOLVED, at, List.of(), "allow(" + args + ")");
            roles.addAll(resolved);
        }
        roles.remove("ADMIN");
        return new Check(Check.ROLES, at, List.copyOf(roles), "allow(" + args + ")");
    }

    private Check policyCheck(Source src, String documentArg, String at) {
        var resolved = resolve(src, documentArg);
        if (resolved == null || resolved.size() != 1)
            return new Check(Check.UNRESOLVED, at, List.of(), "approval policy " + documentArg);
        String type = resolved.getFirst();
        var roles = new TreeSet<>(approvalRoles.apply(type));
        roles.remove("ADMIN");
        return new Check(Check.APPROVAL_POLICY, at, List.copyOf(roles), type);
    }

    /**
     * The string values of a role argument: a literal, or a String, String[] or collection constant (also as {@code
     * CONSTANT.toArray(String[]::new)}).
     */
    private List<String> resolve(Source src, String arg) {
        arg = arg.strip().replaceFirst("\\s*\\.\\s*toArray\\s*\\([^()]*\\)$", "");
        if (arg.matches("\"[^\"]*\"")) return List.of(arg.substring(1, arg.length() - 1));
        Matcher qualified = Pattern.compile("([A-Z]\\w*)\\.([A-Z_][A-Z0-9_]*)").matcher(arg);
        if (qualified.matches()) {
            var owner = type(src, qualified.group(1));
            return owner == null ? null : constant(owner.fqn, qualified.group(2));
        }
        if (arg.matches("[A-Z_][A-Z0-9_]*")) {
            var own = constant(src.fqn, arg);
            if (own != null) return own;
            String owner = src.staticImports.get(arg);
            return owner == null ? null : constant(owner, arg);
        }
        return null;
    }

    private static List<String> constant(String owner, String name) {
        try {
            for (Class<?> c = Class.forName(owner); c != null; c = c.getSuperclass()) {
                Field f;
                try {
                    f = c.getDeclaredField(name);
                } catch (NoSuchFieldException e) {
                    continue;
                }
                f.setAccessible(true);
                Object value = f.get(null);
                if (value instanceof String s) return List.of(s);
                if (value instanceof String[] a) return List.of(a);
                if (value instanceof Collection<?> items)
                    return items.stream().map(String::valueOf).toList();
                return null;
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
        return null;
    }

    // ------------------------------------------------------------------ calls

    /** A call to follow, and the branch condition of its call site (null when unconditional). */
    private record Callee(Source source, Method method, String when) {}

    private List<Callee> callees(Source src, Method m) {
        var out = new ArrayList<Callee>();
        String body = body(src, m);
        var qualified = QUALIFIED_CALL.matcher(body);
        var qualifiedStarts = new HashSet<Integer>();
        while (qualified.find()) {
            qualifiedStarts.add(qualified.start(2));
            String target = qualified.group(1);
            String name = qualified.group(2);
            if (CHECK_CALLS.contains(name)) continue;
            var owners = new ArrayList<Source>();
            if (target.equals("this")) owners.add(src);
            else if (Character.isUpperCase(target.charAt(0))) {
                var t = type(src, target);
                if (t != null) owners.add(t);
            } else {
                for (String typeName : src.variables.getOrDefault(target, Set.of())) {
                    var t = type(src, typeName);
                    if (t != null) owners.add(t);
                }
            }
            String when = owners.isEmpty() ? null : branch(src, m, m.bodyStart() + qualified.start(1));
            for (var owner : owners)
                for (var callee : owner.methods.getOrDefault(name, List.of())) out.add(new Callee(owner, callee, when));
        }
        var bare = IDENTIFIER_CALL.matcher(body);
        while (bare.find()) {
            String name = bare.group(1);
            if (qualifiedStarts.contains(bare.start(1)) || NOT_A_METHOD.contains(name) || CHECK_CALLS.contains(name))
                continue;
            int before = bare.start(1) - 1;
            while (before >= 0 && Character.isWhitespace(body.charAt(before))) before--;
            if (before >= 0 && (body.charAt(before) == '.' || body.charAt(before) == '@')) continue;
            if (before >= 0 && previousWord(body, before + 1).equals("new")) continue;
            var targets = src.methods.getOrDefault(name, List.of());
            String when = targets.isEmpty() ? null : branch(src, m, m.bodyStart() + bare.start(1));
            for (var callee : targets) out.add(new Callee(src, callee, when));
        }
        return out;
    }

    /** A class by simple name as seen from {@code src}: imported, same package, or unique in the source tree. */
    private Source type(Source src, String simple) {
        String imported = src.imports.get(simple);
        if (imported != null) return byFqn.get(imported);
        String pkg = src.fqn.substring(0, src.fqn.lastIndexOf('.'));
        var local = byFqn.get(pkg + "." + simple);
        if (local != null) return local;
        var candidates = bySimpleName.getOrDefault(simple, List.of());
        return candidates.size() == 1 ? candidates.getFirst() : null;
    }

    // ------------------------------------------------------------------ parsing

    private static void index(Source src) {
        var imports = IMPORT.matcher(src.original);
        while (imports.find()) src.imports.put(imports.group(2), imports.group(1) + "." + imports.group(2));
        var statics = STATIC_IMPORT.matcher(src.original);
        while (statics.find()) src.staticImports.put(statics.group(2), statics.group(1));

        String code = src.code;
        var variables = VARIABLE.matcher(code);
        while (variables.find())
            src.variables
                    .computeIfAbsent(variables.group(2), k -> new LinkedHashSet<>())
                    .add(variables.group(1));

        var calls = IDENTIFIER_CALL.matcher(code);
        while (calls.find()) {
            String name = calls.group(1);
            if (NOT_A_METHOD.contains(name)) continue;
            int before = calls.start(1) - 1;
            while (before >= 0 && Character.isWhitespace(code.charAt(before))) before--;
            if (before < 0) continue;
            char c = code.charAt(before);
            if (!(Character.isJavaIdentifierPart(c) || c == '>' || c == ']')) continue;
            if (Character.isJavaIdentifierPart(c) && NOT_A_TYPE.contains(previousWord(code, before + 1))) continue;
            int open = calls.end() - 1;
            int closeParen = close(code, open);
            if (closeParen < 0) continue;
            int i = skipSpace(code, closeParen + 1);
            if (code.startsWith("throws", i)) {
                while (i < code.length() && code.charAt(i) != '{' && code.charAt(i) != ';') i++;
            }
            if (i >= code.length() || code.charAt(i) != '{') continue;
            int end = closeBrace(code, i);
            if (end < 0) continue;
            src.methods.computeIfAbsent(name, k -> new ArrayList<>()).add(new Method(name, calls.start(1), i + 1, end));
        }
    }

    private static boolean isDeclaration(Source src, int open) {
        int close = close(src.code, open);
        int i = skipSpace(src.code, close + 1);
        return i < src.code.length() && (src.code.charAt(i) == '{' || src.code.startsWith("throws", i));
    }

    private static String body(Source src, Method m) {
        return src.code.substring(m.bodyStart(), m.bodyEnd());
    }

    private static String previousWord(String code, int end) {
        int start = end;
        while (start > 0 && Character.isJavaIdentifierPart(code.charAt(start - 1))) start--;
        return code.substring(start, end);
    }

    private static int skipSpace(String code, int i) {
        while (i < code.length() && Character.isWhitespace(code.charAt(i))) i++;
        return i;
    }

    /** The index of the parenthesis closing the one at {@code open} (in stripped code), or -1. */
    private static int close(String code, int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(') depth++;
            else if (c == ')' && --depth == 0) return i;
        }
        return -1;
    }

    private static int closeBrace(String code, int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '{') depth++;
            else if (c == '}' && --depth == 0) return i;
        }
        return -1;
    }

    /** Top-level comma-separated arguments (string literals and nesting respected). */
    static List<String> arguments(String args) {
        var out = new ArrayList<String>();
        int depth = 0;
        boolean string = false;
        var current = new StringBuilder();
        for (int i = 0; i < args.length(); i++) {
            char c = args.charAt(i);
            if (string) {
                current.append(c);
                if (c == '\\' && i + 1 < args.length()) current.append(args.charAt(++i));
                else if (c == '"') string = false;
                continue;
            }
            if (c == '"') string = true;
            if (c == '(' || c == '[' || c == '{' || c == '<') depth++;
            if (c == ')' || c == ']' || c == '}' || c == '>') depth--;
            if (c == ',' && depth == 0) {
                out.add(current.toString().strip());
                current.setLength(0);
                continue;
            }
            current.append(c);
        }
        if (!current.toString().isBlank()) out.add(current.toString().strip());
        return out;
    }

    /**
     * {@code source} with comments, string, character and text-block literals blanked (same length, line breaks kept),
     * so offsets match the original and literal text never looks like code.
     */
    static String strip(String source) {
        var out = new StringBuilder(source.length());
        int i = 0;
        int n = source.length();
        while (i < n) {
            char c = source.charAt(i);
            if (c == '/' && i + 1 < n && source.charAt(i + 1) == '/') {
                while (i < n && source.charAt(i) != '\n') {
                    out.append(' ');
                    i++;
                }
            } else if (c == '/' && i + 1 < n && source.charAt(i + 1) == '*') {
                int end = source.indexOf("*/", i + 2);
                end = end < 0 ? n : end + 2;
                blank(source, i, end, out);
                i = end;
            } else if (source.startsWith("\"\"\"", i)) {
                int end = i + 3;
                while (end < n && !source.startsWith("\"\"\"", end)) end += source.charAt(end) == '\\' ? 2 : 1;
                end = Math.min(n, end + 3);
                out.append('"');
                blank(source, i + 1, end - 1, out);
                out.append('"');
                i = end;
            } else if (c == '"' || c == '\'') {
                int end = i + 1;
                while (end < n && source.charAt(end) != c) end += source.charAt(end) == '\\' ? 2 : 1;
                end = Math.min(n, end + 1);
                out.append(c);
                blank(source, i + 1, end - 1, out);
                out.append(c);
                i = end;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static void blank(String source, int from, int to, StringBuilder out) {
        for (int j = from; j < to; j++) out.append(source.charAt(j) == '\n' ? '\n' : ' ');
    }

    private static Class<?> topLevel(Class<?> c) {
        while (c.getName().contains("$$")) c = c.getSuperclass();
        while (c.getEnclosingClass() != null) c = c.getEnclosingClass();
        return c;
    }

    /** For tests of the scanner itself: the method names indexed in a class. */
    Map<String, Integer> methodCounts(String fqn) {
        var out = new LinkedHashMap<String, Integer>();
        var src = byFqn.get(fqn);
        if (src != null) src.methods.forEach((k, v) -> out.put(k, v.size()));
        return out;
    }
}
