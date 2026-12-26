package lk.dexlanka.erp.web;

import static org.springframework.http.HttpMethod.GET;
import static org.springframework.http.HttpMethod.HEAD;
import static org.springframework.web.servlet.function.RequestPredicates.methods;
import static org.springframework.web.servlet.function.RequestPredicates.path;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;
import lk.dexlanka.erp.platform.ModuleCatalog;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.RouterFunctions;
import org.springframework.web.servlet.function.ServerResponse;

/** Hosts the Vite distribution embedded in the executable JAR by the Windows packaging profile. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "app.web.enabled", havingValue = "true")
class PackagedWebConfiguration implements WebMvcConfigurer {
    private static final String CLASSPATH = "packaged-web";
    private static final String INDEX = "/index.html";
    private static final String FAVICON = "/favicon.svg";
    // V123: the app-shell worker (written by the build), the install manifest and its icons.
    private static final String SERVICE_WORKER = "/sw.js";
    private static final String MANIFEST = "/manifest.webmanifest";
    private static final String ICONS = "/icons/";
    private static final String ICON_FILE = "[a-z0-9][a-z0-9-]*\\.(?:png|svg)";
    private static final Pattern ICON = Pattern.compile(ICONS + ICON_FILE);
    private static final String ASSETS = "/assets/";
    private static final String HASHED_FILE = "[A-Za-z0-9_][A-Za-z0-9_.-]*-[A-Za-z0-9_-]{8}\\.(?:js|css|woff2)";
    private static final Pattern ASSET = Pattern.compile(ASSETS + HASHED_FILE);
    // V131: a shop's cake order page (/order/<slug>, the slug rule of CakePortalCommands).
    private static final Pattern ORDER_PAGE = Pattern.compile("/order/[a-z0-9][a-z0-9-]{1,38}[a-z0-9]/?");
    private static final Pattern ASSET_REFERENCE = Pattern.compile("\\b(src|href)=\"(/assets/[^\"\\s]+)\"");
    // Matches infrastructure/docker/nginx.conf where it matters: printed statements and schedules render a <style>
    // block inside a srcdoc frame, which inherits this policy, so inline styles must be allowed. V127: the customer's
    // payment page posts its signed form to PayHere's hosted checkout (docs/security/PAYMENTS.md).
    private static final String CONTENT_SECURITY_POLICY = "default-src 'none'; script-src 'self'; "
            + "style-src 'self' 'unsafe-inline'; font-src 'self' data:; img-src 'self' data:; connect-src 'self'; "
            + "manifest-src 'self'; worker-src 'self'; base-uri 'none'; "
            + "form-action 'self' https://sandbox.payhere.lk https://www.payhere.lk; frame-ancestors 'none'";

    private final Set<String> pages;

    PackagedWebConfiguration(ModuleCatalog modules) {
        // V127: /pay is the customer's payment link page (no session). V131: /order (the share link) and /cake-order
        // (the customer's status page) too.
        var routes = new HashSet<>(Set.of(
                INDEX,
                "/operator",
                "/operator/",
                "/pay",
                "/pay/",
                "/order",
                "/order/",
                "/cake-order",
                "/cake-order/"));
        for (String page : modules.pages()) {
            if (!page.matches("/(?:[a-z][a-z0-9-]*)?") || "/api".equals(page) || "/error".equals(page)) {
                throw new IllegalStateException("Invalid packaged web route: " + page);
            }
            routes.add(page);
            if (!"/".equals(page)) routes.add(page + "/");
        }
        pages = Set.copyOf(routes);
    }

    @Bean
    @Order(1)
    SecurityFilterChain packagedWebSecurity(HttpSecurity http) throws Exception {
        // The shell is also needed during password changes, two-step sign-in and operator sessions. Only the
        // GET/HEAD allowlist is stateless. All API requests continue through the original session security chain.
        http.securityMatcher(this::isPublicWeb)
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(sessions -> sessions.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .headers(headers -> headers.contentSecurityPolicy(csp -> csp.policyDirectives(CONTENT_SECURITY_POLICY))
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.SAME_ORIGIN)));
        return http.build();
    }

    private boolean isPublicWeb(HttpServletRequest request) {
        if (!GET.matches(request.getMethod()) && !HEAD.matches(request.getMethod())) return false;
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return pages.contains(path)
                || ORDER_PAGE.matcher(path).matches()
                || FAVICON.equals(path)
                || SERVICE_WORKER.equals(path)
                || MANIFEST.equals(path)
                || ICON.matcher(path).matches()
                || ASSET.matcher(path).matches();
    }

    @Bean
    RouterFunction<ServerResponse> packagedWebPages() throws IOException {
        var index = requiredResource(INDEX);
        checkBundle(index);
        var reads = methods(GET, HEAD);
        var page = reads.and(request -> {
            String path = request.requestPath().pathWithinApplication().value();
            return pages.contains(path) || ORDER_PAGE.matcher(path).matches();
        });
        return RouterFunctions.resource(page, index, (resource, headers) -> {
                    headers.setContentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8));
                    headers.setCacheControl(CacheControl.noStore());
                })
                .and(RouterFunctions.resource(
                        reads.and(path(FAVICON)),
                        requiredResource(FAVICON),
                        (resource, headers) -> headers.setCacheControl(CacheControl.noCache())))
                // Revalidated on every load, so a new build is found at once; it takes over after the user's Reload.
                .and(RouterFunctions.resource(
                        reads.and(path(SERVICE_WORKER)), requiredResource(SERVICE_WORKER), (resource, headers) -> {
                            headers.setContentType(new MediaType("text", "javascript", StandardCharsets.UTF_8));
                            headers.setCacheControl(CacheControl.noCache());
                        }))
                .and(RouterFunctions.resource(
                        reads.and(path(MANIFEST)), requiredResource(MANIFEST), (resource, headers) -> {
                            headers.setContentType(
                                    new MediaType("application", "manifest+json", StandardCharsets.UTF_8));
                            headers.setCacheControl(CacheControl.noCache());
                        }));
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler(ASSETS + "{name:" + HASHED_FILE + "}")
                .addResourceLocations("classpath:/" + CLASSPATH + ASSETS)
                .setCacheControl(
                        CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable());
        registry.addResourceHandler(ICONS + "{name:" + ICON_FILE + "}")
                .addResourceLocations("classpath:/" + CLASSPATH + ICONS)
                .setCacheControl(CacheControl.noCache());
    }

    private static void checkBundle(ClassPathResource index) throws IOException {
        var references = ASSET_REFERENCE.matcher(index.getContentAsString(StandardCharsets.UTF_8));
        boolean script = false;
        boolean stylesheet = false;
        while (references.find()) {
            String url = references.group(2);
            if (!ASSET.matcher(url).matches()) throw incompleteBundle("Unexpected asset URL " + url);
            requiredResource(url);
            script |= "src".equals(references.group(1)) && url.endsWith(".js");
            stylesheet |= "href".equals(references.group(1)) && url.endsWith(".css");
        }
        if (!script || !stylesheet) throw incompleteBundle("No build script or stylesheet in " + INDEX);
    }

    private static ClassPathResource requiredResource(String url) {
        var resource = new ClassPathResource(CLASSPATH + url);
        if (!resource.isReadable()) throw incompleteBundle("Missing " + url);
        return resource;
    }

    private static IllegalStateException incompleteBundle(String reason) {
        return new IllegalStateException(
                reason
                        + " in the packaged web app. Run npm run build and rebuild the server with Maven -Pwindows-package clean package.");
    }
}
