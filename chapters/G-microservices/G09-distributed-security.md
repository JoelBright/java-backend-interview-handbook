# G09 — Distributed security

## 1. Metadata and learning objectives

Volume G · Microservices · P0 · Java 25 LTS · Spring Boot 3.5.16 · Spring Security 6.5.x · OAuth 2.0 and OpenID Connect.

Review E07 Spring Security, G02 service contracts and G03 gateways. Explain user delegation and workload identity, verify JWT issuer and audience, apply resource-level authorization, compare bearer and certificate-bound tokens, rotate credentials and threat-model an end-to-end request.

## 2. Executive overview

A customer can view their own order. The same frontend gateway also routes calls to a stock reservation API. An authenticated customer token at the gateway should not automatically gain the order worker's stock permission. A valid signature only establishes that a trusted signer issued the depicted claims. The receiving service also checks the intended recipient, permitted operation and tenant of the actual resource.

Use an identity appropriate to each actor. A user session and a service credential carry different authority. Protect the transport, validate both the identity and its permitted use, and make revocation and rotation operationally testable.

## 3. Fundamentals

| Artifact | Intended consumer | Relevant distinction |
|---|---|---|
| OpenID Connect ID token | Client application | Describes authentication and has the client as an intended audience |
| OAuth access token | Resource server | Authorizes defined API access, according to issuer and resource profile |
| Refresh token | Authorization server | Obtains new access tokens. Store under client security policy |
| Workload certificate | TLS peer | Establishes possession of a private key bound to an identity in a trusted domain |
| Opaque access token | Resource server via an agreed validation protocol | Introspection enables centralized state at the cost of a dependency |

For a browser user, use Authorization Code with PKCE under the current OAuth security guidance. The client generates a verifier, sends its challenge with the authorization request and presents the verifier when exchanging the code. Validate redirect handling and binding to the initiating browser session. OIDC nonce, when used, binds the ID token to the authentication request. The relying party validates the issuer, audience, signature, expiry and protocol-specific claims. A BFF can store tokens server-side and use a secure cookie for its browser session, with appropriate CSRF protections.

A confidential worker uses client credentials for its own authority, with a dedicated workload credential and resource-specific grants. It does not thereby represent the customer. If a downstream service needs delegated user authority, use an approved delegation or token-exchange profile and restrict audience and scopes. Record actor and subject according to the contract. Avoid forwarding an arbitrary user token through every hop.

A JWT normally exposes its decoded claims in signed form. Avoid putting secrets or unnecessary private data in it. Pin trusted issuers, algorithm policy and keys, verify exact audience membership, enforce expiry and applicable not-before times with bounded skew, and separate token profiles. A key identifier selects among trusted keys. It should not determine an attacker-selected verification endpoint. Use stable identities scoped by issuer, not mutable display names.

## 4. Internal mechanics

### Two request paths

```text
Browser -> BFF session -> Order API
                         | token for Order API, user and order ownership
Order worker -> authorization server -> inventory-specific access token
Order worker ==== mutually authenticated TLS ====> Inventory API
                   verified worker identity + allowed action + stored tenant
```

Assume inventory is private, tenants are isolated and replayed reservation requests are idempotent. A gateway can enforce route access, authentication and coarse quotas. The inventory service makes the business decision for `POST /reservations`. It resolves the SKU and tenant from authoritative records, checks allowed action and subject, then commits a claim carrying the authorized principal and operation identity. Downstream calls use local credentials scoped to the task. A read endpoint may return 404 for unauthorized objects where the product contract deliberately avoids disclosing existence.

A service receiving HTTPS through a sidecar must understand where TLS terminates. If the app relies on peer identity in headers, protect the proxy-to-app path and accept those headers only from the trusted proxy, which strips any supplied by callers. Deny direct ingress that bypasses the intended boundary. Recheck trust between gateways. Signature verification or a trusted proxy alone cannot guarantee object-level access.

### mTLS and sender constraint

Mutual TLS validates a trusted server identity and a client certificate. Map the certificate's authorized identity under the configured trust bundle to the allowed workload. SPIFFE identifies workloads by URI within a trust domain and specifies verifiable workload identity documents. Limit trust-domain federation. The fact that a certificate chains to a valid CA does not grant permission to reserve inventory.

A bearer token can be reused by a holder while valid. If an OAuth profile binds an access token to a client certificate, verify that the presented peer certificate matches the token's confirmation binding under the profile. Running bearer authentication on an mTLS network does not automatically bind those artifacts. Validate certificate binding at a point with trustworthy access to the verified peer credential.

### Threat model and boundaries

| Asset and boundary | Failure to consider | Control and check |
|---|---|---|
| Login callback | Code reaches the wrong client session | Strict registered redirects, code challenge and session binding |
| Gateway to inventory | A token meant for order reads is accepted by inventory | Inventory audience, issuer, profile and scope validation |
| Inventory tenant record | An authenticated worker crosses tenant boundaries | Authorize canonical stored tenant for every operation |
| Credentials in telemetry | Authorization headers or secrets become broadly readable | Redact at ingress and in tracing, restrict log access |
| Key distribution | Fresh key is unavailable during rollout | Overlap publication, test verification before signing, alert on unknown keys |
| Internal call path | A broad administrative role reaches ordinary workers | Per-workload identities and minimal action, resource and environment grants |

Start with assets, entry points, trust assumptions, actors and likely abuse. Tie each control to a verification method and an owner. Model availability as well as unauthorized access. JWKS reachability, certificate expiry and skew can deny all access even if no attacker acts.

## 5. Implementation

### Minimal authorization decision

```text
validate signature using trusted issuer key and algorithm
validate issuer, expiry, audience and token profile
look up canonical resource tenant
require permitted principal, tenant and exact operation scope
perform the authorized idempotent write
```

Map invalid credentials to 401 and insufficient authority to 403, subject to the resource-disclosure policy. Verify again at the business service boundary. Bind authorization to the resource used for the mutation, using suitable transaction boundaries if access or tenant ownership can change during the request.

### Executable inventory decision

From the repository root with Java 25, run the following Maven suite.

```shell
mvn -f examples/G09-distributed-security/pom.xml clean verify
```

The example uses NimbusJwtDecoder with a fixed public key and real RSA-signed synthetic tokens. The private keys are generated inside the tests. The explicit `kind` and `tenant` claims are a fictional issuer contract. In a real system use the actual access-token profile and validated claim schema. This lab tests the decoder and resource authorization function directly. It avoids assuming that a mocked authenticated principal validates the real signature or claims. An HTTP integration should wire the decoder as a bean, use Spring Security's resource-server support and enforce the resource decision in the service method called from the controller.

#### [pom.xml](../../examples/G09-distributed-security/pom.xml)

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
    <artifactId>g09-identity</artifactId>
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

#### [src/main/java/handbook/identity/ServiceAccess.java](../../examples/G09-distributed-security/src/main/java/handbook/identity/ServiceAccess.java)

```java
package handbook.identity;

import java.security.interfaces.RSAPublicKey;
import org.springframework.security.oauth2.core.*;
import org.springframework.security.oauth2.jwt.*;

final class ServiceAccess {
    static final String ISSUER = "https://issuer.example.invalid";
    static final String AUDIENCE = "inventory-api";

    static JwtDecoder decoder(RSAPublicKey key) {
        var decoder = NimbusJwtDecoder.withPublicKey(key).build();
        OAuth2TokenValidator<Jwt> profile = jwt ->
            jwt.getAudience() != null && jwt.getAudience().contains(AUDIENCE)
                && jwt.getExpiresAt() != null && "access".equals(jwt.getClaimAsString("kind"))
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(ISSUER), profile));
        return decoder;
    }

    // The tenant argument comes from the stored resource, after loading by its trusted ID.
    static boolean canReserve(Jwt verified, String resourceTenant) {
        String scope = verified.getClaimAsString("scope");
        return resourceTenant != null && resourceTenant.equals(verified.getClaimAsString("tenant"))
            && "order-worker".equals(verified.getSubject())
            && scope != null && java.util.Arrays.asList(scope.split(" ")).contains("stock.reserve");
    }
}
```

## 6. Alternatives and trade-offs

| Choice | Benefits | Operational cost |
|---|---|---|
| Local JWT validation | Low per-request coupling and fast verification | Cached keys, validity windows and delayed revocation |
| Token introspection | Central visibility and revocation decisions | Network latency, outage policy and safe cache duration |
| mTLS with managed workload identity | Strong peer authentication for internal calls | Certificate lifecycle, trust bundles and proxy integration |
| Certificate-bound access token | Limits replay away from the holder's key | Coordinated token issuance and peer credential validation |
| Gateway policy plus domain checks | Shared admission and local object knowledge | Policy consistency and verification on each path |
| Central authorization service | Versioned rules and cross-service visibility | Extra network dependency and need for trustworthy resource context |

Using one shared service credential is easy to deploy but makes attribution and least privilege difficult. Issue separate, short-lived credentials by role and environment. Restrict outgoing calls and topic access as well as ingress.

## 7. Production considerations

Rotate routine JWT signing keys in phases. Publish a new verification key under a distinct ID. Confirm discovery and cache behavior from representative resource servers. Begin signing with the new key while the prior key remains available for old tokens. Retire it after the longest permitted old-token lifetime, skew and operational propagation requirements. Monitor unknown-key failures. For compromise, follow incident policy and prioritize revocation or denial of the compromised key, even if some active sessions must be re-established. Treat JWKS from an approved issuer as trusted configuration.

For workload TLS, distinguish trust-anchor rotation from leaf rotation. Distribute overlapping trust bundles first, then issue new leaves, verify incoming and outgoing traffic in both directions and remove the retired trust only when the remaining paths support the replacement. Automate renewal with jitter and monitor time until expiry. Keep an offline recovery path for a broken trust rollout. Avoid logging private keys, bearer tokens, refresh tokens and secret material to diagnose a renewal.

Move service secrets through approved distribution with auditable access and restricted lifetimes. If a static credential must rotate, enable the replacement, verify dependent processes, revoke the old value and confirm it can no longer authenticate. Reload behavior matters. A file updated on disk may leave a client using its old in-memory value. Never bake secrets into an image. Rotate independently across environments and grant minimal resource actions.

Instrument authentication and authorization failures by route and stable reason. Correlate signature, issuer, audience and expiry errors with issuer release, key changes and clock drift. Keep individual decisions in restricted audit logs. Present consistent error responses where detailed reasons would reveal resource existence. Protect authorization configuration, tests and audit sinks as security-critical components.

## 8. Interview questions and answers

1. **Why is valid signature insufficient?** It ties claims to a signing key. The API must also verify issuer, audience, validity window and token profile, then enforce operation and resource policy.
2. **What does OAuth grant versus OIDC?** OAuth defines delegated or client access patterns. OIDC adds a standardized identity layer for authenticating a user to a client.
3. **What does PKCE protect?** It binds redemption of an authorization code to the client instance holding the verifier. Keep redirect and session defenses in the flow as well.
4. **What identity does client credentials give the API?** The client's own authority under the issuer's contract. Passing a user identifier in the request does not grant delegated rights.
5. **Why authorize at the service if the gateway has a filter?** The service knows which exact row, tenant and operation are involved. It also needs protection on any authorized path bypassing the public edge.
6. **Does mutual TLS replace scopes?** It establishes the authenticated peer at the negotiated boundary. The application still decides which effects that identity may perform.
7. **What if a worker receives a valid token for a different API?** Reject it by audience. Sharing a signer across services is normal and does not make claims interchangeable.
8. **Can an API revoke a locally verified JWT instantly?** Local signature checking usually accepts a still-valid token under the current keys. Short lifetime, introspection, revocation state or emergency key denial change the trade-off.
9. **Why use exact scope matching?** Substring matches confuse permissions such as stock.reserve.preview and stock.reserve. Parse the issuer's scope representation and require the exact action.
10. **How do you evaluate a shared CA?** Identify which workloads and intermediaries it can authenticate, enforce expected identity rather than chain membership alone and narrow federation and allowed roles.

## 9. Production scenarios

### Inventory rejects most calls after a signing rotation

Compare affected instances' key IDs, cache age, configured issuer and endpoint reachability. Check whether the new key was distributed before use. Restore a healthy publication path. If the old key remains safe and valid, use the approved rollout recovery plan. Keep audience and signature checks in place. Test old and new tokens against recovered instances.

### One tenant sees another tenant's order

Restrict the affected route, preserve request and authorization audit evidence and determine the impacted records. Trace the stored tenant, token subject and tenant and which resource the write or read actually used. Repair the service-side decision and test cross-tenant access through every entry point. Check cache keys for equivalent mistakes and verify legitimate traffic afterward.

### Sidecar certificates fail during promotion

Compare trust bundle versions, peer names and expiry across old and new instances. Establish which TLS leg failed. Recover bundle distribution and verify both client and server identity. Keep peer verification active while repairing the rollout. Add renewal monitoring and a staging test with overlapping trust.

### An operator finds bearer tokens in trace attributes

Restrict access to the affected telemetry and invoke the organization's credential incident process. Identify credential classes, expiry and current exposure, then revoke or rotate according to their authority. Redact sensitive headers before export and test sampling and error branches. Review access logs and retention without copying live credentials into incident notes.

## 10. Solved problems

### 1. Decide which inventory requests are authorized

Given expected issuer I, audience inventory-api, one access-token profile, allowed subject order-worker, required stock.reserve and stored tenant east, evaluate these inputs.

| Input | Decision |
|---|---|
| Trusted signer, purpose correct, unexpired, order-worker, exact reserve, east | Allow |
| Trusted signer and scope, audience shipping-api | Reject authentication |
| Valid inventory token, scope stock.reserve.preview | Deny action |
| Valid inventory token for worker and tenant east, resource tenant west | Deny resource |
| Correct claims signed by an unrelated generated key | Reject authentication |
| Correct claims with expiration missing or expired beyond skew | Reject authentication |

Run the decoder first and use only its validated Jwt in the decision. Compare authoritative resource scope, subject and an exact member of the parsed scope list. An unknown resource should follow the API's disclosure policy. Claim membership checks are O(a+s) for a audiences and s scopes, besides cryptographic verification and bounded token parsing. Set token size limits at ingress and test legitimate authority as well as rejection.

### 2. Plan a signing-key overlap

Assume old tokens live fifteen minutes, maximum validator skew is one minute and the planned switch occurs at 12:00. If the issuer stops signing the old key at 12:00, leave its verification key until at least 12:16, then apply any additional operational margin required by your distribution. Publish the new key before 12:00 and independently verify cache refresh and availability. A configured cache TTL tells you how old a cache can be in steady state, not whether the new key reached inaccessible clients.

Test a token issued at 11:59:59, a token using the new key at 12:00 and an unknown key. If an issuer continued using the old key until 12:05, restart the overlap calculation from 12:05. For a compromise, follow revocation requirements on the shorter emergency timescale. The bound needs constant arithmetic for one issuer and key. Validation across replicas scales with distinct rollout and cache configurations.

### 3. Verify real signed claims in Java

Generate temporary key pairs. Sign tokens with each policy mismatch while keeping other claims correct. With a valid token, verify approval only for east inventory and confirm an unrelated worker or scope cannot reserve it. The implementation assumes the tenant argument comes from a trusted resource lookup, so the API layer must test that wiring. The tests prove the decoder checks and local policy without issuing real credentials.

#### [src/test/java/handbook/identity/ServiceAccessTest.java](../../examples/G09-distributed-security/src/test/java/handbook/identity/ServiceAccessTest.java)

```java
package handbook.identity;

import java.security.*;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.*;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtException;
import static org.junit.jupiter.api.Assertions.*;

class ServiceAccessTest {
    static KeyPair keys() throws GeneralSecurityException {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    String token(KeyPair signer, String issuer, String audience, String kind,
                 String scope, String subject, Instant expiry) throws JOSEException {
        var builder = new JWTClaimsSet.Builder().issuer(issuer).audience(audience)
            .subject(subject).claim("kind", kind).claim("scope", scope).claim("tenant", "east");
        if (expiry != null) builder.expirationTime(Date.from(expiry));
        var jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), builder.build());
        jwt.sign(new RSASSASigner(signer.getPrivate()));
        return jwt.serialize();
    }

    final Instant active = Instant.now().plusSeconds(300);

    @Test void authenticatesButEnforcesResourceAndOperation() throws Exception {
        var key = keys();
        var decoder = ServiceAccess.decoder((RSAPublicKey) key.getPublic());
        var valid = decoder.decode(token(key, ServiceAccess.ISSUER, ServiceAccess.AUDIENCE,
            "access", "stock.view stock.reserve", "order-worker", active));
        assertTrue(ServiceAccess.canReserve(valid, "east"));
        assertFalse(ServiceAccess.canReserve(valid, "west"));
        assertFalse(ServiceAccess.canReserve(valid, null));
        var readOnly = decoder.decode(token(key, ServiceAccess.ISSUER, ServiceAccess.AUDIENCE,
            "access", "stock.reserve.preview", "order-worker", active));
        assertFalse(ServiceAccess.canReserve(readOnly, "east"));
        var other = decoder.decode(token(key, ServiceAccess.ISSUER, ServiceAccess.AUDIENCE,
            "access", "stock.reserve", "shipping-worker", active));
        assertFalse(ServiceAccess.canReserve(other, "east"));
    }

    @Test void rejectsUntrustedTokensBeforeAuthorization() throws Exception {
        var key = keys();
        var otherKey = keys();
        var decoder = ServiceAccess.decoder((RSAPublicKey) key.getPublic());
        for (String bad : new String[]{
            token(otherKey, ServiceAccess.ISSUER, ServiceAccess.AUDIENCE,
                  "access", "stock.reserve", "order-worker", active),
            token(key, "https://other.example.invalid", ServiceAccess.AUDIENCE,
                  "access", "stock.reserve", "order-worker", active),
            token(key, ServiceAccess.ISSUER, "shipping-api",
                  "access", "stock.reserve", "order-worker", active),
            token(key, ServiceAccess.ISSUER, ServiceAccess.AUDIENCE,
                  "identity", "stock.reserve", "order-worker", active),
            token(key, ServiceAccess.ISSUER, ServiceAccess.AUDIENCE,
                  "access", "stock.reserve", "order-worker", active.minusSeconds(600)),
            token(key, ServiceAccess.ISSUER, ServiceAccess.AUDIENCE,
                  "access", "stock.reserve", "order-worker", null)
        }) assertThrows(JwtException.class, () -> decoder.decode(bad));
    }
}
```



## 11. Quick revision

- Use distinct identity and authority for user, client and workload.
- Validate issuer, audience, algorithm, expiry and token purpose at the receiving service.
- Check exact permissions against trusted resource metadata.
- Prove each hop's peer identity. Honor explicit sender constraints when used.
- Define overlap, rollback and emergency revocation before a rotation.
- Threat-model the failure of dependencies alongside credential misuse.

## 12. References

- [RFC 9700 OAuth 2.0 security best current practice](https://www.rfc-editor.org/rfc/rfc9700.html)
- [RFC 8705 mutual TLS and certificate-bound access tokens](https://www.rfc-editor.org/rfc/rfc8705.html)
- [OpenID Connect Core](https://openid.net/specs/openid-connect-core-1_0.html)
- [Spring Security 6.5 JWT resource server](https://docs.spring.io/spring-security/reference/6.5/servlet/oauth2/resource-server/jwt.html)
- [RFC 8725 JWT best current practices](https://www.rfc-editor.org/rfc/rfc8725.html)
- [SPIFFE workload identity concepts](https://spiffe.io/docs/latest/spiffe-about/spiffe-concepts/)

<!-- next-lts-addendum -->
## 13. Navigation and verification

[Previous · G08 — Reliable message processing](G08-reliable-message-processing.md) · [Progress](../../PROGRESS.md) · [Handbook](../../README.md)

**G09 generated.** Next is [G10 — Observability and incident response](G10-observability-and-incident-response.md) (P0).

**Verification.** Java 25 Maven clean verify passed two JUnit tests with zero failures, errors or skips. The decoder verified signatures and token claims against locally generated keys. The application decision exercised exact scope, workload and tenant checks. OAuth flows, network enforcement, certificate rotation and key distribution are reviewed designs outside this unit-level fixture.
