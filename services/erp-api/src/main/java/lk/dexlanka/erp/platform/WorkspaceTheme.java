package lk.dexlanka.erp.platform;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * V110 (MB-3a): a workspace's theme tokens (see {@link ThemeTokens}). Reads and writes are scoped by the authenticated
 * workspace; only administrators change them, once per {@code Idempotency-Key}, with an audit entry holding the changed
 * tokens before and after.
 */
@Service
public class WorkspaceTheme {
    public record Update(Map<String, Object> tokens) {}

    private final Store store;

    WorkspaceTheme(Store store) {
        this.store = store;
    }

    /** The stored sparse tokens ({@code {}} when the workspace uses the defaults); sent to every member by /auth/me. */
    public Map<String, Object> tokens(String tenant) {
        var rows = store.list("SELECT tokens::text AS tokens FROM workspace_themes WHERE tenant_id=?", tenant);
        return rows.isEmpty()
                ? Map.of()
                : store.decode(rows.getFirst().get("tokens").toString());
    }

    /** The admin view: stored tokens, the defaults they apply to, the catalogue's choices and contrast warnings. */
    public Map<String, Object> read(Actor actor) {
        actor.allow("ADMIN");
        var rows = store.list(
                "SELECT t.tokens::text AS tokens,t.revision,t.updated_at,u.name AS updated_by FROM workspace_themes t"
                        + " JOIN users u ON u.tenant_id=t.tenant_id AND u.id=t.updated_by WHERE t.tenant_id=?",
                actor.tenant());
        var row = rows.isEmpty() ? null : rows.getFirst();
        Map<String, Object> tokens =
                row == null ? Map.of() : store.decode(row.get("tokens").toString());
        var result = new LinkedHashMap<String, Object>();
        result.put("schema", ThemeTokens.SCHEMA);
        result.put("tokens", tokens);
        result.put("defaults", ThemeTokens.defaults());
        result.put("revision", row == null ? 0 : row.get("revision"));
        result.put("updatedAt", row == null ? null : row.get("updated_at"));
        result.put("updatedBy", row == null ? null : row.get("updated_by"));
        result.put("warnings", ThemeTokens.contrastWarnings(tokens));
        result.put(
                "choices",
                Map.of(
                        "colors", ThemeTokens.COLORS,
                        "fonts", ThemeTokens.FONTS,
                        "densities", ThemeTokens.DENSITIES,
                        "navigation", ThemeTokens.NAVIGATION,
                        "signInLayouts", ThemeTokens.SIGN_IN_LAYOUTS,
                        "fontScale", Map.of("min", ThemeTokens.FONT_SCALE_MIN, "max", ThemeTokens.FONT_SCALE_MAX),
                        "radius", Map.of("min", ThemeTokens.RADIUS_MIN, "max", ThemeTokens.RADIUS_MAX)));
        return result;
    }

    @Transactional
    public Map<String, Object> save(Actor actor, Update update, String key) {
        actor.allow("ADMIN");
        return store.once(actor, key, "workspace-theme", update, () -> {
            var tokens = ThemeTokens.normalize(update == null ? null : update.tokens());
            var before = tokens(actor.tenant());
            int revision = store.db()
                    .queryForObject(
                            "INSERT INTO workspace_themes(tenant_id,token_schema,tokens,updated_by) VALUES(?,?,?::jsonb,?)"
                                    + " ON CONFLICT (tenant_id) DO UPDATE SET token_schema=EXCLUDED.token_schema,"
                                    + " tokens=EXCLUDED.tokens,revision=workspace_themes.revision+1,"
                                    + " updated_by=EXCLUDED.updated_by,updated_at=now() RETURNING revision",
                            Integer.class,
                            actor.tenant(),
                            ThemeTokens.SCHEMA,
                            store.encode(tokens),
                            actor.id());
            store.audit(
                    actor,
                    "WORKSPACE_THEME_CHANGED",
                    actor.tenant(),
                    tokens.isEmpty() ? "Reset the workspace theme to the defaults" : "Updated the workspace theme",
                    "WORKSPACE_THEME",
                    actor.tenant(),
                    ThemeTokens.flat(before),
                    ThemeTokens.flat(tokens));
            var result = new LinkedHashMap<String, Object>();
            result.put("saved", true);
            result.put("revision", revision);
            result.put("tokens", tokens);
            result.put("warnings", ThemeTokens.contrastWarnings(tokens));
            return result;
        });
    }
}
