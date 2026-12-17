package handbook.receipts;

import handbook.receipts.DeliveryConfig.Draft;
import handbook.receipts.DeliveryConfig.Sender;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

@Service
public class ReceiptService {
    private final Sender standard;
    private final Sender urgent;
    private final ObjectProvider<Draft> drafts;
    private volatile boolean ready;

    ReceiptService(Sender standard, @Qualifier("urgent") Sender urgent,
                   ObjectProvider<Draft> drafts) {
        this.standard = standard;
        this.urgent = urgent;
        this.drafts = drafts;
    }

    @PostConstruct
    void initialize() { ready = true; }

    @PreDestroy
    void stop() { ready = false; }

    public String issue(String paymentId) {
        if (!ready) throw new IllegalStateException("service inactive");
        if (paymentId.isBlank()) throw new IllegalArgumentException("payment ID");
        Draft draft = drafts.getObject();
        return "draft " + draft.number() + " " + standard.accept(paymentId);
    }

    public String alert(String paymentId) {
        if (!ready) throw new IllegalStateException("service inactive");
        if (paymentId.isBlank()) throw new IllegalArgumentException("payment ID");
        return urgent.accept(paymentId);
    }
}
