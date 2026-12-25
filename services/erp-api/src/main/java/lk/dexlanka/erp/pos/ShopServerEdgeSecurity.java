package lk.dexlanka.erp.pos;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;

/**
 * V126: the security chain of {@code /edge-api/**}, ahead of the session chain. Stateless: no session is read or
 * created, no cookie and no CSRF token apply (a shop server is not a browser); every endpoint except pairing checks the
 * device credential itself ({@link ShopServerEdgeService#authenticate}). Nothing else is served under this prefix.
 */
@Configuration
class ShopServerEdgeSecurity {
    @Bean
    @Order(2)
    SecurityFilterChain shopServerEdgeChain(HttpSecurity http) throws Exception {
        http.securityMatcher("/edge-api/**")
                .authorizeHttpRequests(a -> a.requestMatchers("/edge-api/v1/**")
                        .permitAll()
                        .anyRequest()
                        .denyAll())
                .csrf(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .securityContext(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .exceptionHandling(e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)));
        return http.build();
    }
}
