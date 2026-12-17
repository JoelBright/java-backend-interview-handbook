# E07 — Spring Security

## 1. Metadata and learning objectives

**Volume E · Spring Framework and Spring Boot · P0 · Java 25 LTS**

- **Prerequisites** · E03 on proxies, E04 on the servlet pipeline, HTTP headers and browser origins.
- **Lab** · [Local receipt service](../../examples/E07-spring-security/) with Boot 3.5.16, Spring Security 6.5.11, Framework 6.2.19, Nimbus JOSE + JWT 9.37.4 and JUnit Jupiter.
- **Goals** · Trace a request through filter and method authorization, distinguish browser protections from API permissions, explain token purpose and test authentication failures independently of access denials.

[Filter chain](#4-internal-mechanics) · [Run the lab](#5-implementation) · [Interview answers](#8-interview-questions-and-answers) · [Solved problems](#10-solved-problems) · [Revision](#11-quick-revision)

## 2. Executive overview

A receipt endpoint accepts a correctly signed access token for Lee. The request asks for Sam's receipt. The token has the required read scope. Should the API return the data?

**No.** A trusted issuer established Lee's identity and a general permission to read receipts. The service still needs to decide whether Lee may read this particular record. The lab returns 403. When the token comes from an untrusted issuer, the same route returns 401 because the API cannot accept the credential.

Think of four decisions in order. Which security chain owns the request? Which principal, if any, is authenticated? Does that principal have permission to request this operation? Does the policy allow access to this object in this tenant? Browser protections add independent conditions to some requests.

## 3. Fundamentals

### Security vocabulary

| Concept | Meaning | Example |
|---|---|---|
| Principal | The identity represented in an authenticated request | Subject `sam` at the trusted issuer |
| Credential | Evidence used to authenticate | A bearer access token |
| Authentication | Spring representation of an authentication request or result | A validated JWT authentication with authorities |
| SecurityContext | Container for the current Authentication | Context established during servlet request processing |
| Authority | A permission string granted to a principal | `SCOPE_receipts.read` |
| Role | A convention for grouping permissions | `hasRole("SUPPORT")` normally checks `ROLE_SUPPORT` |
| Authorization | Whether a specific action is allowed under policy | Read your own receipts only |

An authenticated principal can represent an application rather than a person. A client-credentials token needs an explicit service policy. Never infer that every `sub` represents a human user or that identities are globally unique across issuers.

### Password storage and upgrade

A password verifier needs a salted, adaptive, one-way password hash. A fast digest alone makes large numbers of guesses cheap. A random salt separates equal passwords across records. The work factor controls the cost of checking a candidate. Select a reviewed encoder such as Argon2id or bcrypt according to applicable policy and deployment constraints. Benchmark memory, latency and concurrent authentication capacity on the deployment hardware.

Spring's `PasswordEncoder` exposes `encode`, `matches` and `upgradeEncoding`. With `DelegatingPasswordEncoder`, the stored prefix identifies the encoder. This allows migration while verifying existing records. After successful authentication with an older format, compute a replacement using the submitted password and update the stored verifier safely. Preserve a concurrent password reset by checking the old value or version during the update.

Use rate limiting, safe recovery flows, generic failure messages and stronger factors where required. Never log raw passwords, encoded verifiers or authorization headers. The resource server here verifies access tokens. Password storage is a separate local test for an identity service that actually owns credentials.

### OAuth 2.0, OpenID Connect and JWT

OAuth 2.0 delegates access. OpenID Connect (OIDC) adds an identity layer for a client signing in a user. JWT is a token representation. An access token may also be opaque. A signed JWT normally exposes readable claims, so avoid unnecessary personal information.

| Artifact | Intended recipient | What the recipient does |
|---|---|---|
| Authorization code | Client, for redemption at the authorization server | Exchange it with the bound redirect URI and PKCE verifier |
| ID token | OIDC client | Validate the sign-in assertion for that client, including applicable nonce checks |
| Access token | Resource server named by its audience | Validate token profile and authorize permitted operations |
| Refresh token | Authorization server's token endpoint | Renew authorized access subject to client binding and policy |
| Session cookie | Application that established the session | Locate or validate session state under browser security controls |

An API should reject an ID token presented as an access token even when both use the same signing keys. Require the intended issuer, audience and profile. The lab uses a private issuer contract with `token_use=access`. RFC 9068 defines a different standardized access token profile with explicit token typing and required claims. Do not claim conformance from a custom claim check alone.

### Authorization code flow with PKCE

```mermaid
sequenceDiagram
    participant B as Browser
    participant C as OIDC client
    participant A as Authorization server
    participant R as Receipts API
    B->>C: Start sign-in
    C->>B: Redirect with state, nonce and PKCE challenge
    B->>A: Authorization request
    A->>B: Authenticate and authorize
    B->>C: Callback with code and state
    C->>A: Redeem code with verifier and applicable client authentication
    A-->>C: ID token, access token and optional refresh token
    C->>C: Validate sign-in response and establish session
    C->>R: Bearer access token
    R-->>C: Authorized resource
```

This example uses a server-side client. Bind the browser initiation and callback, validate state, use an exact registered redirect URI and a fresh high-entropy verifier with the S256 challenge method. For OIDC validate issuer, audience, signature, expiry and any nonce sent in the request, plus applicable client-specific checks. PKCE binds redemption to the verifier. It does not authenticate a public application as a confidential client.

Keep refresh tokens out of resource requests and URLs. For public clients follow current OAuth guidance on sender-constrained refresh tokens or rotation with replay detection. Define revocation, inactivity expiry and a response to refresh-token reuse. Coordinate simultaneous refreshes in a client to avoid treating an accidental double refresh as two independent sessions.

## 4. Internal mechanics

### Which filter chain runs?

```text
Servlet container
  DelegatingFilterProxy
    FilterChainProxy
      first matching SecurityFilterChain
        security context setup
        CORS and CSRF processing where configured
        authentication filters
        exception translation around downstream authorization
        request authorization
          DispatcherServlet -> Portal -> proxied Receipts
      security context cleanup
```

This is a conceptual route. The concrete filters depend on configuration. An authentication filter may handle its own failure before downstream exception translation. A controller advice cannot be assumed to handle an exception raised before MVC dispatch.

1. The servlet proxy delegates to the Spring-managed security infrastructure. `FilterChainProxy` selects the first matching chain. A later chain does not add its restrictions to an earlier match.
2. `securityMatcher` selects a chain. Inside that chain, `requestMatchers` selects the authorization rule. The lab puts the narrow API chain first and a catch-all chain second. Both close unmatched paths with denyAll.
3. For the bearer API, the authentication filter extracts the credential. An authentication manager delegates to a suitable provider. A JWT decoder verifies the trusted signature and validates claims. A converter turns accepted scope values into authorities.
4. The resulting Authentication is available through the security context. Servlet applications ordinarily use thread-local context for the current execution. Do not rely on implicit propagation to arbitrary worker threads. Use a supported propagation mechanism or reauthorize a separately authenticated command.
5. Request authorization checks the HTTP operation. Method security is enabled separately. A proxy checks `@PreAuthorize` before invoking the service. As in E03, a direct call on the target can bypass proxy advice.
6. A protected bearer endpoint challenges a missing or unacceptable credential with 401. A valid principal lacking permission normally receives 403. A CSRF rejection or CORS failure can also produce 403. The status alone does not establish which component refused access.

### JWT validation is a sequence of trust decisions

The lab pins a generated RSA public key with the decoder's RS256 default. The private signing key exists only in the test configuration. The issuer string is compared locally. It does not trigger issuer discovery in this public-key setup.

- Select allowed algorithms and trusted verification keys from server configuration. For a rotating JWK set, treat key identifiers as selectors within a trusted key source.
- Preserve Spring's issuer and timestamp validators when adding application validators. Registering a new validator can replace the existing validator chain.
- Require an expiry when the profile demands it. Checking an expiry when present and rejecting missing expiry are separate rules. Validate `nbf` when supplied and allow bounded clock skew.
- Check the audience representing this resource server, token purpose and required identity fields. Apply scope and object policy after acceptance.
- Local validation can keep accepting an already issued credential until it expires unless additional revocation checks exist. Opaque-token introspection can centralize active-state checks at the cost of latency and availability dependencies.

### CORS and CSRF solve different problems

An origin consists of scheme, host and port. CORS governs a browser's cross-origin interaction with a server. For a cross-origin request using an Authorization header, the browser can first send an OPTIONS preflight. CORS processing must occur before authentication rejects that preflight. The allowlist in this lab permits a single origin, GET and the Authorization header for API paths.

CSRF concerns unwanted operations made possible when a browser automatically supplies credentials such as session cookies. A browser can submit some cross-origin requests even if it cannot read their responses. Protect unsafe methods with Spring's CSRF mechanism for browser sessions. Use suitable Secure, HttpOnly and SameSite cookie settings as additional controls. Keep GET free of state-changing business operations.

A stateless service may still use credentials the browser sends automatically. Assess credential transport before changing CSRF policy. This lab retains CSRF protection and exposes only GET for API business requests. The browser POST test supplies a simulated authenticated user and compares missing and valid CSRF tokens.

## 5. Implementation

### Minimal method policy

Illustrative Spring bean method with method security enabled.

```java
@PreAuthorize("hasAuthority('SCOPE_receipts.read')")
public Receipt summary(UUID id) {
    return repository.findAuthorizedReceipt(id);
}
```

The example assumes the repository applies a trusted caller and tenant restriction. A method-name promise is insufficient without a corresponding query and denial tests. For a real receipt ID, obtain the authenticated identity from trusted context and select by receipt ID plus tenant and owner. Treat the path value as a requested identifier only.

### Run the local lab

From the handbook root with Maven using JDK 25, run the following.

```shell
mvn -v
mvn -f examples/E07-spring-security/pom.xml clean verify
mvn -f examples/E07-spring-security/pom.xml "-Dtest=AccessTest#invalidToken" test
```

The full suite runs 17 cases. The test context supplies its own ephemeral verification key. The API uses the actual bearer filter and decoder with signed tokens. MockMvc performs servlet dispatch in process. No listening port, live account, browser session login or network connection to an issuer is needed.

| Request | Expected outcome |
|---|---|
| GET /api/receipts/sam without a token | 401 with Bearer challenge |
| Trusted access token for Sam with receipts.read | 200 and `receipt for sam` |
| Untrusted signer, wrong audience or invalid time | 401 |
| Lee with correct scope, or Sam without scope | 403 |
| Allowed preflight | 200 with the selected origin |
| Authenticated preferences POST without CSRF token | 403 |
| Same browser fixture with a CSRF token | 200 |

The browser chain assumes an already established identity for testing and supplies no production login mechanism. The single-issuer fixture treats the requested receipt owner as the resource key. The endpoint returns synthetic text. Production ownership must come from an authoritative record. The browser preferences handler acknowledges a request without persisting data.

### Complete application listings

#### [pom.xml](../../examples/E07-spring-security/pom.xml)

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
    <modelVersion>4.0.0</modelVersion>
    <parent>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-starter-parent</artifactId>
        <version>3.5.16</version>
        <relativePath/>
    </parent>
    <groupId>handbook</groupId>
    <artifactId>e07-access</artifactId>
    <version>1.0.0</version>
    <properties>
        <java.version>25</java.version>
    </properties>
    <dependencies>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-web</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-oauth2-resource-server</artifactId>
        </dependency>
        <dependency>
            <groupId>org.springframework.security</groupId>
            <artifactId>spring-security-test</artifactId>
            <scope>test</scope>
        </dependency>
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-test</artifactId>
            <scope>test</scope>
            <exclusions>
                <exclusion>
                    <groupId>org.mockito</groupId>
                    <artifactId>mockito-core</artifactId>
                </exclusion>
                <exclusion>
                    <groupId>org.mockito</groupId>
                    <artifactId>mockito-junit-jupiter</artifactId>
                </exclusion>
            </exclusions>
        </dependency>
    </dependencies>
</project>
```

#### [src/main/java/handbook/access/AccessConfig.java](../../examples/E07-spring-security/src/main/java/handbook/access/AccessConfig.java)

```java
package handbook.access;

import java.security.interfaces.RSAPublicKey;
import java.util.List;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.cors.*;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
@EnableMethodSecurity
public class AccessConfig {
    static final String ISSUER = "https://login.example.invalid";
    static final String ORIGIN = "https://portal.example.invalid";

    @Bean
    JwtDecoder decoder(RSAPublicKey trustedKey) {
        var decoder = NimbusJwtDecoder.withPublicKey(trustedKey).build();
        OAuth2TokenValidator<Jwt> profile = token -> {
            var audiences = token.getAudience();
            if (audiences != null && audiences.contains("receipts-api")
                    && "access".equals(token.getClaims().get("token_use"))
                    && token.getExpiresAt() != null
                    && token.getSubject() != null && !token.getSubject().isBlank()) {
                return OAuth2TokenValidatorResult.success();
            }
            return OAuth2TokenValidatorResult.failure(
                    new OAuth2Error("invalid_token", "Unexpected token profile", null));
        };
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(ISSUER), profile));
        return decoder;
    }

    @Bean
    @Order(1)
    SecurityFilterChain api(HttpSecurity http, JwtDecoder decoder) throws Exception {
        var cors = new CorsConfiguration();
        cors.setAllowedOrigins(List.of(ORIGIN));
        cors.setAllowedMethods(List.of("GET"));
        cors.setAllowedHeaders(List.of("Authorization"));
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/**", cors);
        return http.securityMatcher("/api/**")
                .cors(c -> c.configurationSource(source))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.GET, "/api/receipts/*")
                        .hasAuthority("SCOPE_receipts.read")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(decoder)))
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain browser(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(a -> a
                .requestMatchers(HttpMethod.POST, "/preferences").authenticated()
                .anyRequest().denyAll()).build();
    }
}
```

#### [src/main/java/handbook/access/Receipts.java](../../examples/E07-spring-security/src/main/java/handbook/access/Receipts.java)

```java
package handbook.access;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.parameters.P;

public class Receipts {
    @PreAuthorize("hasAuthority('SCOPE_receipts.read') and #owner == authentication.name")
    public String read(@P("owner") String owner) {
        return "receipt for " + owner;
    }
}
```

#### [src/main/java/handbook/access/Portal.java](../../examples/E07-spring-security/src/main/java/handbook/access/Portal.java)

```java
package handbook.access;

import org.springframework.web.bind.annotation.*;

@RestController
public class Portal {
    private final Receipts receipts;

    public Portal(Receipts receipts) { this.receipts = receipts; }

    @GetMapping("/api/receipts/{owner}")
    public String receipt(@PathVariable("owner") String owner) {
        return receipts.read(owner);
    }

    @PostMapping("/preferences")
    public String preferences() { return "accepted"; }
}
```

## 6. Alternatives and trade-offs

| Choice | Strength | Operational consideration |
|---|---|---|
| Server session with opaque cookie | Server controls invalidation and keeps upstream tokens away from browser scripts | Session storage, cross-node access, cookie settings and CSRF |
| Browser-facing backend with OIDC | Centralizes login and refresh handling | Another trusted service must protect session and token storage |
| Locally validated JWT access token | Verification can continue during a short issuer outage if trusted keys are available | Key rotation, expiry and permission staleness |
| Opaque token with introspection | Authorization server can reflect revocation centrally | Runtime dependency and a trade-off between cache lifetime and revocation responsiveness |
| Request rule | Fast rejection before controller work | Other callers can bypass a web-only check |
| Method policy and scoped query | Enforces the use case close to protected data | Needs consistent invocation through the proxy and a trustworthy tenant model |

A common arrangement combines URL checks, service authorization and tenant-scoped database operations. Each answers a distinct question. Avoid duplicating complex, drifting policy expressions across controllers. Keep policy ownership clear and write tests for every supported entry point.

## 7. Production considerations

### Trust, rotation and availability

Maintain an explicit list of trusted issuers and audiences per environment. With multiple issuers, use issuer-qualified subject identifiers. A tenant header can select among already authorized memberships. It cannot grant membership.

Plan a key rotation window that covers caches and outstanding token validity. Publish new public keys before issuing tokens signed with them. Retain appropriately trusted old verification keys for valid outstanding tokens during normal rotation. Emergency compromise requires an incident-specific invalidation decision. Monitor verification failures without storing credentials. If a required verification key cannot be obtained, do not authorize the request.

### Browser and session policy

A server-side login should rotate the session identifier on authentication, use protected cookies and define idle and absolute limits. Distinguish local logout, server-side session termination, authorization-server logout and token revocation. Clearing a cookie does not revoke an access token previously issued to another client.

If the browser must send cookies cross-origin, configure exact origins and credentials deliberately. A wildcard origin is incompatible with credentialed browser responses. Protect the actual write even if an approved origin passed preflight. Consider content security controls and output encoding separately because malicious script executing on an approved origin has a different trust position.

### Diagnostics without secrets

Count failures by bounded categories such as missing credential, validation failure, scope denial and object denial. Log a correlation ID and appropriate policy decision metadata with controlled access. Avoid secrets, raw claims, personal identifiers in metric labels and untrusted exception text. Return a consistent public error. If resource existence is sensitive, use a deliberate, uniform disclosure policy for absent and inaccessible records.

For an incident, identify the selected chain, HTTP method and normalized route, whether the request was a preflight, the credential transport, the validation result and the final authorization decision. Reproduce locally with synthetic credentials and a fixed test policy.

## 8. Interview questions and answers

### 1. What is the difference between securityMatcher and requestMatchers?

The former decides whether the entire chain applies. The latter selects authorization rules within that chain. A broad chain ordered first can hide the API chain. If no chain matches, Spring Security's chain selection provides no protection for that request. I include a deliberate fallback and verify an otherwise unmapped path.

### 2. Why can a signed token be unacceptable?

A valid signature establishes integrity under a particular key. The key must be trusted for the selected issuer and algorithm. The token must be intended for this resource, valid at the current time and of an accepted purpose. Our tests change one of these assumptions at a time.

### 3. Why use an ID token for sign-in but an access token for an API?

The ID token describes the authentication to the client. Its audience and purpose belong to that client relationship. The access token conveys delegated permissions for a resource server. Sharing an issuer and key does not make them interchangeable.

### 4. When would you expect 401 versus 403?

On our bearer endpoint, a missing or rejected token triggers a 401 challenge. An accepted principal without sufficient scope or ownership gets 403. For a browser POST I also check CSRF because that filter can reject the request before the authorization decision I intended to test.

### 5. Why allow a preflight without a bearer token?

The browser asks whether it may send a cross-origin request with particular headers. The preflight itself generally lacks the actual request's credentials. Approving that metadata permits the browser to try the operation. The subsequent business request still needs authentication and authorization.

### 6. Does using JWT remove CSRF risk?

JWT describes the representation of a credential. If a browser attaches it automatically in a cookie, an unintended request may carry it. I examine credential transport and state-changing operations before changing protection. A token held by script raises separate exposure risks.

### 7. Why enforce authorization at both controller entry and the service?

The web rule can reject a missing scope early. The service can evaluate domain ownership and may also be invoked by a job or another adapter. I test through the deployed proxy and check the data predicate. Direct self-invocation still requires the reasoning from E03.

### 8. How can a password verifier recognize a password if identical inputs yield different strings?

The encoded value includes the parameters and salt needed for verification. The encoder's matches operation uses the stored format to verify the candidate. Generating a new hash and comparing the result as a string typically fails because it uses a new salt.

### 9. How do JWTs affect revocation latency?

A self-contained token can remain acceptable to a resource server using cached trusted keys until it expires. Short access lifetimes, appropriate refresh controls and a targeted state check can limit exposure. Central checks carry latency and availability costs. I choose them based on the required revocation window.

### 10. What does a successful security test prove?

It depends on the boundary. A mock principal exercises downstream authorization but skips credential validation. A locally signed token can exercise decoding, scope conversion and request authorization. A browser and a real issuer are needed for evidence about redirect handling, cookie behavior and operational key rotation.

## 9. Production scenarios

### A. A new login integration signs users in but the API responds 401

Confirm which token the client sends and compare the configured issuer, audience, token profile and clock with the intended contract using safe diagnostics. The client might be presenting an ID token. Correct the requested resource and scopes, then test an accepted access token and a rejected ID token. Keep the resource server's validation policy intact.

### B. A support role sees receipts from another tenant

Assume the request rule checks a role while the query uses only a receipt ID. Restrict the affected capability while investigating access records. Require explicit tenant membership and scope every lookup to the authorized tenant. Treat elevated cross-tenant access as a separate audited workflow. Add cases with the same local user identifier in two tenants and a user whose membership has been revoked.

### C. Browser requests fail after a portal domain migration

Compare the full origin, including scheme and port. Inspect the preflight before investigating JWT validation. Update the explicit list for the approved deployment and verify both the new origin and a disallowed one. For a session-backed write, also check cookie policy, CSRF token delivery and the actual POST. A successful command-line client alone cannot demonstrate browser behavior.

### D. A refresh request succeeds but the client loses the response

With refresh rotation, the old token may already be invalid. Retrying it concurrently may trigger the authorization server's reuse protections. Serialize refreshes per session and follow the issuer's recovery policy. Require a fresh sign-in if the client cannot establish a valid successor securely. Never fall back to accepting an expired API token.

## 10. Solved problems

### Problem 1 — Separate identity failure from permission denial

**Input.** Sam and Lee request Sam's receipt. A valid access token includes the API audience, subject, expiry and scope. The test changes one condition per case.

**Solution.** `bearer` creates a short-lived token signed by the local fixture. `valid` verifies the positive path. `anonymous` checks the challenge. `invalidToken` covers seven invalid credentials, including a signature from another locally generated key and absent expiry. `forbidden` keeps the token acceptable but changes scope or subject. The result changes from 401 to 403. Expiry and future-start cases use five minutes of separation to avoid ordinary clock-skew tolerance.

**Edge case.** The issuer and purpose cases are signed with the same trusted key. Without those cases a signature-only implementation could appear correct. Using a mock JWT principal for every test would bypass decoder validation entirely.

### Problem 2 — Prove the ownership rule survives another entry path

**Input.** Lee has the read authority and directly calls the service for Sam. Expect denial before returning receipt text.

**Solution.** `serviceChecksOwner` installs an authenticated test principal and calls the injected Spring bean. The `@P` annotation gives the expression a stable parameter name. The scope condition succeeds but the owner check fails. Calling a new Receipts object directly would not exercise method advice.

For an actual database-backed service add a test that a denied request returns no protected data and performs no write. Use an authenticated subject plus a trusted tenant selection in the data query. Never accept a caller-supplied owner as evidence of ownership.

### Problem 3 — Distinguish browser failures

**Input.** Two origins issue a GET preflight. A simulated logged-in user posts preferences twice.

**Solution.** `preflight` accepts the configured origin and verifies the response header. `unlistedOrigin` rejects a different one. `browserPost` repeats the same authenticated request with and without a CSRF token. Only the token-bearing request succeeds. `denyUnlisted` establishes that a user identity alone does not open unlisted paths.

These are filter and MVC tests. They do not exercise a browser's cookie jar, redirect behavior or enforcement of the CORS response. Cover those separately in a browser integration environment when deploying the application.

### Problem 4 — Verify passwords without comparing new hashes

**Input.** Generate a fresh synthetic password, the same value again and a changed candidate.

**Solution.** `passwordCheck` produces a stored verifier, calls matches for both candidates and checks that a second encoding of the same input differs. This validates positive and negative matching and demonstrates per-encoding variability. Password cost tuning requires separate measurements on the intended hardware. The test does not establish a production work factor.

### Complete test fixture

#### [src/test/java/handbook/access/AccessTest.java](../../examples/E07-spring-security/src/test/java/handbook/access/AccessTest.java)

```java
package handbook.access;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.*;
import java.security.*;
import java.security.interfaces.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = AccessTest.Config.class)
@AutoConfigureMockMvc
class AccessTest {
    private static final String PATH = "/api/receipts/sam";

    @SpringBootConfiguration
    @EnableAutoConfiguration
    @Import({AccessConfig.class, Receipts.class, Portal.class})
    static class Config {
        @Bean
        KeyPair keys() throws Exception {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        }

        @Bean
        RSAPublicKey trusted(KeyPair keys) {
            return (RSAPublicKey) keys.getPublic();
        }
    }

    @Autowired MockMvc mvc;
    @Autowired KeyPair keys;
    @Autowired Receipts receipts;

    private String bearer(String scenario) throws Exception {
        Instant now = Instant.now();
        var claims = new JWTClaimsSet.Builder()
                .issuer(scenario.equals("issuer") ? "https://other.invalid" : AccessConfig.ISSUER)
                .audience(scenario.equals("audience") ? "different-api" : "receipts-api")
                .subject(scenario.equals("owner") ? "lee" : "sam")
                .claim("scope", scenario.equals("scope") ? "profile" : "receipts.read")
                .claim("token_use", scenario.equals("purpose") ? "id" : "access");
        if (!scenario.equals("no-expiry")) {
            claims.expirationTime(Date.from(now.plusSeconds(scenario.equals("expired") ? -300 : 300)));
        }
        if (scenario.equals("future")) claims.notBeforeTime(Date.from(now.plusSeconds(300)));
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
        KeyPair signer = scenario.equals("untrusted") ? new Config().keys() : keys;
        jwt.sign(new RSASSASigner((RSAPrivateKey) signer.getPrivate()));
        return "Bearer " + jwt.serialize();
    }

    @Test
    void valid() throws Exception {
        mvc.perform(get(PATH).header("Authorization", bearer("valid")))
                .andExpect(status().isOk()).andExpect(content().string("receipt for sam"));
    }

    @Test
    void anonymous() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"issuer", "audience", "purpose", "expired", "future",
                            "no-expiry", "untrusted"})
    void invalidToken(String problem) throws Exception {
        mvc.perform(get(PATH).header("Authorization", bearer(problem)))
                .andExpect(status().isUnauthorized());
    }

    @ParameterizedTest
    @ValueSource(strings = {"scope", "owner"})
    void forbidden(String problem) throws Exception {
        mvc.perform(get(PATH).header("Authorization", bearer(problem)))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(username = "lee", authorities = "SCOPE_receipts.read")
    void serviceChecksOwner() {
        assertThatThrownBy(() -> receipts.read("sam")).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void preflight() throws Exception {
        mvc.perform(options(PATH).header("Origin", AccessConfig.ORIGIN)
                .header("Access-Control-Request-Method", "GET")
                .header("Access-Control-Request-Headers", "Authorization"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", AccessConfig.ORIGIN));
    }

    @Test
    void unlistedOrigin() throws Exception {
        mvc.perform(options(PATH).header("Origin", "https://other.invalid")
                .header("Access-Control-Request-Method", "GET"))
                .andExpect(status().isForbidden());
    }

    @Test
    void browserPost() throws Exception {
        mvc.perform(post("/preferences").with(user("sam"))).andExpect(status().isForbidden());
        mvc.perform(post("/preferences").with(user("sam")).with(csrf()))
                .andExpect(status().isOk());
    }

    @Test
    void denyUnlisted() throws Exception {
        mvc.perform(get("/unlisted").with(user("sam"))).andExpect(status().isForbidden());
    }

    @Test
    void passwordCheck() {
        var encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
        var sample = UUID.randomUUID().toString();
        var encoded = encoder.encode(sample);
        assertThat(encoder.matches(sample, encoded)).isTrue();
        assertThat(encoder.matches(sample + "x", encoded)).isFalse();
        assertThat(encoder.encode(sample)).isNotEqualTo(encoded);
    }
}
```


## 11. Quick revision

| Observation | Check |
|---|---|
| Unexpected redirect on an API path | Chain order and entry point |
| 401 with a signed token | Trusted key, algorithm, issuer, audience, time and purpose |
| 403 with a valid scope | Ownership, tenant, method policy and CSRF where applicable |
| Browser fails while a direct client succeeds | Origin, preflight, cookies and CSRF |
| Logout leaves API access usable | Token lifetime, session termination and revocation policy |
| Mock user tests pass but real requests fail | Decoder and scope mapping coverage |

**Interview takeaway.** “I identify the chain first. I then distinguish credential acceptance, operation permission and access to the specific record. I test each denial separately and account for browser-supplied credentials.”

## 12. References

- Spring Security 6.5 [servlet architecture](https://docs.spring.io/spring-security/reference/6.5/servlet/architecture.html), [method security](https://docs.spring.io/spring-security/reference/6.5/servlet/authorization/method-security.html) and [JWT resource server](https://docs.spring.io/spring-security/reference/6.5/servlet/oauth2/resource-server/jwt.html) describe request and service boundaries.
- [CORS integration](https://docs.spring.io/spring-security/reference/6.5/servlet/integrations/cors.html) and [CSRF protection](https://docs.spring.io/spring-security/reference/6.5/servlet/exploits/csrf.html) explain preflight and state-changing browser requests.
- [Password storage](https://docs.spring.io/spring-security/reference/6.5/features/authentication/password-storage.html) and [PasswordEncoder](https://docs.spring.io/spring-security/reference/6.5/servlet/authentication/passwords/password-encoder.html) cover adaptive verification and migration.
- [RFC 9700, OAuth security best practice](https://www.rfc-editor.org/rfc/rfc9700.html), [OpenID Connect Core](https://openid.net/specs/openid-connect-core-1_0.html) and [RFC 9068, JWT access token profile](https://www.rfc-editor.org/rfc/rfc9068.html) define protocol protections and token purposes.

<!-- next-lts-addendum -->

## 13. Navigation and verification

[Previous · E06 — Spring transaction management](E06-spring-transaction-management.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**E07 generated.** Next is [E08 — Scheduling, asynchronous and reactive Spring](E08-scheduling-asynchronous-and-reactive-spring.md) (P1).

**Verification.** Temurin 25.0.5.1+2 and Maven 3.9.9 clean verify passed all 17 cases with zero failures, errors or skips. The in-process tests used generated RSA keys, Spring's JWT decoder, security filters, method advice and password encoder. Browser identities were simulated. OAuth redirects, refresh rotation, live key discovery and a real identity provider were outside the lab.
