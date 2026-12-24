package com.hisabo.api;

import com.hisabo.profile.*;
import com.hisabo.storage.PgWorkspace;
import java.io.IOException;
import java.util.*;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.annotation.RequestScope;

@Configuration
public class WorkspaceSecurity {
  private final String origin;
  private final boolean sql;
  private final boolean google;

  public WorkspaceSecurity(Environment env) {
    origin = env.getProperty("HISABO_ORIGIN", "");
    sql = "postgres".equals(env.getProperty("ledger.storage", "xml"));
    google = "google".equals(env.getProperty("ledger.login", "local"));
    boolean prod = env.matchesProfiles("prod") || env.containsProperty("RAILWAY_PROJECT_ID");
    if (prod && !(sql && google))
      throw new IllegalStateException("Production requires Google and PostgreSQL");
    if (google && !sql) throw new IllegalStateException("Sign-in requires PostgreSQL");
    if (!google
        && !Set.of("127.0.0.1", "localhost", "::1")
            .contains(env.getRequiredProperty("server.address")))
      throw new IllegalStateException("Local access requires a loopback address");
  }

  @Bean
  @ConditionalOnProperty(name = "ledger.login", havingValue = "google")
  ClientRegistrationRepository googleClient(Environment env) {

    if (!origin.matches("https://[a-zA-Z0-9.-]+(:[0-9]+)?")
        && !(env.matchesProfiles("local") && origin.equals("http://localhost:5173")))
      throw new IllegalStateException("Set a trusted origin with no trailing slash");
    var google =
        CommonOAuth2Provider.GOOGLE
            .getBuilder("google")
            .clientId(env.getRequiredProperty("GOOGLE_CLIENT_ID"))
            .clientSecret(env.getRequiredProperty("GOOGLE_CLIENT_SECRET"))
            .scope("openid", "email")
            .redirectUri(origin + "/api/login/oauth2/code/google")
            .build();
    return new InMemoryClientRegistrationRepository(google);
  }

  @Bean
  SecurityFilterChain access(HttpSecurity http) throws Exception {
    if (!google) {
      // Existing offline desktop API has no login cookie. Keep it loopback-only.
      return http.authorizeHttpRequests(a -> a.anyRequest().permitAll())
          .csrf(c -> c.disable())
          .build();
    }
    return http.authorizeHttpRequests(
            a ->
                a.dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ERROR)
                    .permitAll()
                    .requestMatchers(
                        "/api/health",
                        "/api/session",
                        "/api/oauth2/authorization/google",
                        "/api/login/oauth2/code/google")
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .requestCache(c -> c.disable())
        .exceptionHandling(e -> e.authenticationEntryPoint((req, res, ex) -> res.setStatus(401)))
        .oauth2Login(
            o ->
                o.authorizationEndpoint(a -> a.baseUri("/api/oauth2/authorization"))
                    .redirectionEndpoint(r -> r.baseUri("/api/login/oauth2/code/*"))
                    .defaultSuccessUrl(origin + "/overview", true)
                    .failureUrl(origin + "/overview?login=failed"))
        .logout(
            l ->
                l.logoutUrl("/api/logout")
                    .invalidateHttpSession(true)
                    .logoutSuccessHandler((req, res, auth) -> res.setStatus(204)))
        .build();
  }

  @Bean(destroyMethod = "cleanup")
  @Primary
  @RequestScope
  @ConditionalOnProperty(name = "ledger.storage", havingValue = "postgres")
  ProfileService accountProfiles(Environment env, ExcelLedgerWriter excel) throws IOException {
    String issuer = "local", subject = "development";
    if (google) {
      var auth = SecurityContextHolder.getContext().getAuthentication();
      if (auth == null
          || !auth.isAuthenticated()
          || !(auth.getPrincipal() instanceof OidcUser user)
          || !"https://accounts.google.com".equals(user.getIssuer().toString()))
        throw new org.springframework.security.access.AccessDeniedException("Sign in required");
      issuer = user.getIssuer().toString();
      subject = user.getSubject();
    }
    var ds = new PGSimpleDataSource();
    ds.setURL(env.getRequiredProperty("HISABO_JDBC_URL"));
    ds.setUser(env.getRequiredProperty("HISABO_DB_USER"));
    ds.setPassword(env.getRequiredProperty("HISABO_DB_PASSWORD"));
    return ProfileService.postgres(new PgWorkspace(ds, issuer, subject), excel);
  }

  @RestController
  static class SessionApi {
    private final WorkspaceSecurity config;

    SessionApi(WorkspaceSecurity config) {
      this.config = config;
    }

    @GetMapping("/api/session")
    Map<String, Object> session(jakarta.servlet.http.HttpServletRequest request) {
      if (!config.google) return Map.of("mode", config.sql ? "postgres" : "xml", "signedIn", true);
      var auth = SecurityContextHolder.getContext().getAuthentication();
      boolean ok = auth != null && auth.getPrincipal() instanceof OidcUser;
      return Map.of(
          "mode",
          "google",
          "signedIn",
          ok,
          "csrf",
          ok ? ((CsrfToken) request.getAttribute(CsrfToken.class.getName())).getToken() : "");
    }
  }
}
