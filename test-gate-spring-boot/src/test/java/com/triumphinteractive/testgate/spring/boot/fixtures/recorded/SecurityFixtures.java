package com.triumphinteractive.testgate.spring.boot.fixtures.recorded;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.ReactiveAuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationResult;
import org.springframework.security.authorization.ReactiveAuthorizationManager;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.SecurityWebFiltersOrder;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.userdetails.ReactiveUserDetailsService;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.WebFilterExchange;
import org.springframework.security.web.server.authentication.AuthenticationWebFilter;
import org.springframework.security.web.server.authentication.ServerAuthenticationConverter;
import org.springframework.security.web.server.authentication.ServerAuthenticationFailureHandler;
import org.springframework.security.web.server.authentication.ServerAuthenticationSuccessHandler;
import org.springframework.security.web.server.authentication.logout.ServerLogoutHandler;
import org.springframework.security.web.server.authentication.logout.ServerLogoutSuccessHandler;
import org.springframework.security.web.server.authorization.AuthorizationContext;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.security.web.server.context.ServerSecurityContextRepository;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatcher;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.config.EnableWebFlux;
import org.springframework.web.server.ServerWebExchange;

/*
 * A reactive application with Spring Security, and its own class for each contract that Spring Security asks for an
 * exchange: who the users are, which paths are guarded, who may pass, and what is answered to the others.
 */

/** The users of the application. The manager of Spring Security asks it for every sign-in with a password. */
class Accounts implements ReactiveUserDetailsService {

    @Override
    public Mono<UserDetails> findByUsername(String username) {
        return Mono.fromSupplier(() -> username.equals("owner") || username.equals("guest")
                ? User.withUsername(username).password("{noop}secret").roles(username.toUpperCase(Locale.ROOT)).build()
                : null);
    }
}

/**
 * Remembers every user that it was asked for. It knows the users only as the type of Spring Security, so nothing in
 * its code names {@link Accounts}.
 */
class KnownAccounts implements ReactiveUserDetailsService {

    private final ReactiveUserDetailsService accounts;
    private final Map<String, Mono<UserDetails>> known = new ConcurrentHashMap<>();

    KnownAccounts(ReactiveUserDetailsService accounts) {
        this.accounts = accounts;
    }

    @Override
    public Mono<UserDetails> findByUsername(String username) {
        return known.computeIfAbsent(username, name -> accounts.findByUsername(name).cache());
    }
}

class ApiPaths implements ServerWebExchangeMatcher {

    @Override
    public Mono<MatchResult> matches(ServerWebExchange exchange) {
        return exchange.getRequest().getPath().value().startsWith("/api/") ? MatchResult.match()
                : MatchResult.notMatch();
    }
}

class OwnersOnly implements ReactiveAuthorizationManager<AuthorizationContext> {

    @Override
    public Mono<AuthorizationResult> authorize(Mono<Authentication> authentication, AuthorizationContext context) {
        return authentication
                .map(user -> user.getAuthorities().stream().anyMatch(role -> role.getAuthority().equals("ROLE_OWNER")))
                .defaultIfEmpty(false)
                .map(AuthorizationDecision::new);
    }
}

class PlainEntryPoint implements ServerAuthenticationEntryPoint {

    @Override
    public Mono<Void> commence(ServerWebExchange exchange, AuthenticationException exception) {
        exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
        return exchange.getResponse().setComplete();
    }
}

class PlainDenied implements ServerAccessDeniedHandler {

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, AccessDeniedException denied) {
        exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
        return exchange.getResponse().setComplete();
    }
}

/** A sign-in with a token in a header, next to the one with a password. */
class HeaderToken implements ServerAuthenticationConverter {

    @Override
    public Mono<Authentication> convert(ServerWebExchange exchange) {
        return Mono.justOrEmpty(exchange.getRequest().getHeaders().getFirst("X-Token"))
                .map(token -> UsernamePasswordAuthenticationToken.unauthenticated("token", token));
    }
}

class TokenManager implements ReactiveAuthenticationManager {

    @Override
    public Mono<Authentication> authenticate(Authentication authentication) {
        return "good".equals(authentication.getCredentials())
                ? Mono.just(UsernamePasswordAuthenticationToken.authenticated("token", null,
                        AuthorityUtils.createAuthorityList("ROLE_OWNER")))
                : Mono.error(new BadCredentialsException("The token is not good"));
    }
}

class Welcome implements ServerAuthenticationSuccessHandler {

    @Override
    public Mono<Void> onAuthenticationSuccess(WebFilterExchange exchange, Authentication authentication) {
        return exchange.getChain().filter(exchange.getExchange());
    }
}

class Rejected implements ServerAuthenticationFailureHandler {

    @Override
    public Mono<Void> onAuthenticationFailure(WebFilterExchange exchange, AuthenticationException exception) {
        exchange.getExchange().getResponse().setStatusCode(HttpStatus.LOCKED);
        return exchange.getExchange().getResponse().setComplete();
    }
}

/** Keeps nothing: every request brings what it needs. */
class Contexts implements ServerSecurityContextRepository {

    @Override
    public Mono<Void> save(ServerWebExchange exchange, SecurityContext context) {
        return Mono.empty();
    }

    @Override
    public Mono<SecurityContext> load(ServerWebExchange exchange) {
        return Mono.empty();
    }
}

class Farewell implements ServerLogoutHandler {

    @Override
    public Mono<Void> logout(WebFilterExchange exchange, Authentication authentication) {
        return Mono.empty();
    }
}

class SignedOut implements ServerLogoutSuccessHandler {

    @Override
    public Mono<Void> onLogoutSuccess(WebFilterExchange exchange, Authentication authentication) {
        exchange.getExchange().getResponse().setStatusCode(HttpStatus.NO_CONTENT);
        return exchange.getExchange().getResponse().setComplete();
    }
}

@RestController
class SecuredController {

    @GetMapping("/open")
    Mono<String> open() {
        return Mono.just("open");
    }

    @GetMapping("/api/greeting")
    Mono<String> greeting() {
        return ReactiveSecurityContextHolder.getContext()
                .map(context -> "hello " + context.getAuthentication().getName());
    }
}

@Configuration
@EnableWebFlux
@EnableWebFluxSecurity
class SecuredWeb {

    @Bean
    SecuredController securedController() {
        return new SecuredController();
    }

    @Bean
    SecurityWebFilterChain chain(ServerHttpSecurity http) {
        Contexts contexts = new Contexts();
        PlainEntryPoint entryPoint = new PlainEntryPoint();
        AuthenticationWebFilter tokens = new AuthenticationWebFilter(new TokenManager());
        tokens.setServerAuthenticationConverter(new HeaderToken());
        tokens.setAuthenticationSuccessHandler(new Welcome());
        tokens.setAuthenticationFailureHandler(new Rejected());
        tokens.setSecurityContextRepository(contexts);
        return http.securityMatcher(new ApiPaths())
                .csrf(csrf -> csrf.disable())
                .securityContextRepository(contexts)
                .httpBasic(basic -> basic.authenticationEntryPoint(entryPoint))
                .exceptionHandling(handling -> handling.authenticationEntryPoint(entryPoint)
                        .accessDeniedHandler(new PlainDenied()))
                .logout(logout -> logout.logoutUrl("/api/logout").logoutHandler(new Farewell())
                        .logoutSuccessHandler(new SignedOut()))
                .addFilterAt(tokens, SecurityWebFiltersOrder.AUTHENTICATION)
                .authorizeExchange(exchanges -> exchanges.anyExchange().access(new OwnersOnly()))
                .build();
    }

    static void exercise(ApplicationContext context) {
        WebTestClient client = WebTestClient.bindToApplicationContext(context).build();
        client.get().uri("/open").exchange().expectStatus().isOk();
        client.get().uri("/api/greeting").exchange().expectStatus().isUnauthorized();
        client.get().uri("/api/greeting").headers(headers -> headers.setBasicAuth("owner", "secret")).exchange()
                .expectStatus().isOk().expectBody(String.class).isEqualTo("hello owner");
        client.get().uri("/api/greeting").headers(headers -> headers.setBasicAuth("owner", "other")).exchange()
                .expectStatus().isUnauthorized();
        client.get().uri("/api/greeting").headers(headers -> headers.setBasicAuth("guest", "secret")).exchange()
                .expectStatus().isForbidden();
        client.get().uri("/api/greeting").header("X-Token", "good").exchange()
                .expectStatus().isOk().expectBody(String.class).isEqualTo("hello token");
        client.get().uri("/api/greeting").header("X-Token", "bad").exchange()
                .expectStatus().isEqualTo(HttpStatus.LOCKED);
        client.post().uri("/api/logout").exchange().expectStatus().isNoContent();
    }
}

@Configuration
@Import(SecuredWeb.class)
class SecuredConfiguration {

    @Bean
    Accounts accounts() {
        return new Accounts();
    }
}

@SpringJUnitConfig(SecuredConfiguration.class)
class SecuredFirstRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        SecuredWeb.exercise(context);
    }
}

@SpringJUnitConfig(SecuredConfiguration.class)
class SecuredSecondRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        SecuredWeb.exercise(context);
    }
}

@Configuration
@Import(SecuredWeb.class)
class KnownAccountsConfiguration {

    @Bean
    KnownAccounts accounts() {
        return new KnownAccounts(new Accounts());
    }
}

@SpringJUnitConfig(KnownAccountsConfiguration.class)
class KnownAccountsFirstRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        SecuredWeb.exercise(context);
    }
}

@SpringJUnitConfig(KnownAccountsConfiguration.class)
class KnownAccountsSecondRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        SecuredWeb.exercise(context);
    }
}
