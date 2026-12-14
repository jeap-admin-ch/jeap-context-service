package ch.admin.bit.jeap.context.web;

import ch.admin.bit.jeap.security.resource.token.AuthoritiesResolver;
import ch.admin.bit.jeap.security.resource.token.JeapAuthenticationConverter;
import ch.admin.bit.jeap.security.resource.validation.JeapJwtDecoderFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/**
 * The security of the indexing service's REST API.
 * <p>
 * The API is authenticated with a bearer token exactly like the chain of the jEAP security starter, but without CSRF
 * protection: it is called by clients that hold a token and no browser session, so a CSRF token neither exists nor
 * adds anything, while its absence would reject every request that changes something. Authorization is declared
 * per endpoint with semantic roles. The actuator and the Swagger UI stay with the chains of the jEAP security,
 * monitoring and Swagger starters.
 */
@Configuration
public class IndexingWebSecurityConfiguration {

    static final String API_PATH_PREFIX = "/api";

    /**
     * Registered with a higher precedence than the chains of the jEAP security starter, which use orders relative to
     * {@link Ordered#LOWEST_PRECEDENCE}.
     */
    @Bean
    @Order(Ordered.LOWEST_PRECEDENCE - 20)
    SecurityFilterChain indexingApiSecurityFilterChain(HttpSecurity http, JeapJwtDecoderFactory jeapJwtDecoderFactory,
                                                       AuthoritiesResolver authoritiesResolver) {
        return http
                .securityMatcher(API_PATH_PREFIX + "/**")
                .authorizeHttpRequests(requests -> requests.anyRequest().fullyAuthenticated())
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .oauth2ResourceServer(resourceServer -> resourceServer.jwt(jwt -> jwt
                        .decoder(jeapJwtDecoderFactory.createJwtDecoder())
                        .jwtAuthenticationConverter(new JeapAuthenticationConverter(authoritiesResolver))))
                .build();
    }
}
