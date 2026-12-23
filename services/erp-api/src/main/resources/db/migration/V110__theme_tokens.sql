-- V110 MB-3a white-label theme tokens: one row per workspace holding only the tokens that differ from the built-in
-- defaults (colours for light and dark, including status colours; body and heading font from a fixed list; font
-- scale; corner radius; density; navigation style; sign-in layout). No row, or an empty object, is today's look.
-- The accent colour and logo stay in V96 (tenants.brand_color, tenants.brand_logo).
--
-- The API validates every token against its catalogue (lk.dexlanka.erp.platform.ThemeTokens). The database adds a
-- second, structural guard so that no stored value can carry CSS or markup: every leaf is a number or a short string
-- of letters, digits, '_' and '#' (hex colours and enum ids); no arrays, booleans or nulls; at most 4 KB; and every
-- value under colors.<mode> is a six-digit hex colour string.
--
-- MB-3c (theme editor with draft, publish and history) will add a versions table keyed by (tenant_id, revision) and
-- treat this row as the published theme; `revision` already counts every saved change and `token_schema` names the
-- token catalogue version the row was written with.

CREATE FUNCTION workspace_theme_tokens_safe(tokens jsonb) RETURNS boolean
    LANGUAGE sql IMMUTABLE STRICT PARALLEL SAFE AS $$
SELECT jsonb_typeof(tokens) = 'object'
   AND octet_length(tokens::text) <= 4096
   AND NOT jsonb_path_exists(tokens, 'strict $.** ? (@.type() == "array" || @.type() == "boolean" || @.type() == "null")')
   AND NOT jsonb_path_exists(tokens, 'strict $.** ? (@.type() == "string" && !(@ like_regex "^[#A-Za-z0-9_]{1,32}$"))')
   AND (tokens->'colors' IS NULL OR jsonb_typeof(tokens->'colors') = 'object')
   AND NOT jsonb_path_exists(tokens, 'lax $.colors.* ? (@.type() != "object")')
   AND NOT jsonb_path_exists(tokens, 'lax $.colors.*.* ? (@.type() != "string" || !(@ like_regex "^#[0-9a-fA-F]{6}$"))')
$$;

CREATE TABLE workspace_themes (
    tenant_id text PRIMARY KEY REFERENCES tenants(id),
    token_schema integer NOT NULL DEFAULT 1 CHECK (token_schema = 1),
    tokens jsonb NOT NULL DEFAULT '{}'::jsonb CHECK (workspace_theme_tokens_safe(tokens)),
    revision integer NOT NULL DEFAULT 1 CHECK (revision > 0),
    updated_by text NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now(),
    FOREIGN KEY (tenant_id, updated_by) REFERENCES users(tenant_id, id)
);
