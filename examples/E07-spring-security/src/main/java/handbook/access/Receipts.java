package handbook.access;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.parameters.P;

public class Receipts {
    @PreAuthorize("hasAuthority('SCOPE_receipts.read') and #owner == authentication.name")
    public String read(@P("owner") String owner) {
        return "receipt for " + owner;
    }
}
