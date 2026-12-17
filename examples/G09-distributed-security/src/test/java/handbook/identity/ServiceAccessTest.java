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
