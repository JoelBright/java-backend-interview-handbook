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
