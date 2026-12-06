package lk.dexlanka.erp.industry;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * V53: the shipped industry packages, read once at startup from {@code industry-packages/index.json} and the version
 * files it lists ({@code industry-packages/<code>/<version>.json}). Every file is checked by {@link PackageFormat}; a
 * broken file stops the API from starting (like {@code entitlements/modules.json}), so a bad package never reaches a
 * workspace. Package versions are immutable once released: a change is a new version file.
 */
@Component
class PackageCatalog {
    static final String ROOT = "industry-packages/";
    private static final JsonMapper INDEX = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();

    /** One loaded version: the checked definition and the SHA-256 of the file (recorded with every apply). */
    record Loaded(PackageDefinition definition, String sha256) {}

    record IndexEntry(String code, List<String> versions) {}

    record Index(List<IndexEntry> packages) {}

    /** Package code → versions in ascending order. */
    private final Map<String, TreeMap<String, Loaded>> packages;

    @Autowired
    PackageCatalog() {
        this(load());
    }

    PackageCatalog(Map<String, TreeMap<String, Loaded>> packages) {
        this.packages = Collections.unmodifiableMap(packages);
    }

    private static Map<String, TreeMap<String, Loaded>> load() {
        Index index;
        try (var in = new ClassPathResource(ROOT + "index.json").getInputStream()) {
            index = INDEX.readValue(in, Index.class);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read the industry package index " + ROOT + "index.json", e);
        }
        var out = new LinkedHashMap<String, TreeMap<String, Loaded>>();
        if (index.packages() == null) return out;
        for (var entry : index.packages()) {
            if (entry.code() == null
                    || !PackageFormat.PACKAGE_CODE.matcher(entry.code()).matches())
                throw new IllegalStateException(ROOT + "index.json: invalid package code " + entry.code());
            if (out.containsKey(entry.code()))
                throw new IllegalStateException(ROOT + "index.json: package " + entry.code() + " is listed twice");
            if (entry.versions() == null || entry.versions().isEmpty())
                throw new IllegalStateException(ROOT + "index.json: package " + entry.code() + " lists no version");
            var versions = new TreeMap<String, Loaded>(PackageFormat::compareVersions);
            for (String version : entry.versions()) {
                String file = ROOT + entry.code() + "/" + version + ".json";
                String json;
                try (var in = new ClassPathResource(file).getInputStream()) {
                    json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                } catch (IOException e) {
                    throw new UncheckedIOException("Cannot read the industry package file " + file, e);
                }
                var definition = PackageFormat.parse(file, json, entry.code(), version);
                if (versions.put(version, new Loaded(definition, sha256(json))) != null)
                    throw new IllegalStateException(ROOT + "index.json: " + file + " is listed twice");
            }
            out.put(entry.code(), versions);
        }
        return out;
    }

    static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    List<String> codes() {
        return new ArrayList<>(packages.keySet());
    }

    /** Versions of a package, newest first. */
    List<Loaded> versions(String code) {
        var versions = packages.get(code);
        if (versions == null) return List.of();
        return new ArrayList<>(versions.descendingMap().values());
    }

    Optional<Loaded> latest(String code) {
        var versions = packages.get(code);
        return versions == null
                ? Optional.empty()
                : Optional.of(versions.lastEntry().getValue());
    }

    /** The version, or 404. */
    Loaded get(String code, String version) {
        var versions = packages.get(code);
        var loaded = versions == null || version == null ? null : versions.get(version);
        if (loaded == null)
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Industry package " + code + " version " + version + " does not exist");
        return loaded;
    }
}
