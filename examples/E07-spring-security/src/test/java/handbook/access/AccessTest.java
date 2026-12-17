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
