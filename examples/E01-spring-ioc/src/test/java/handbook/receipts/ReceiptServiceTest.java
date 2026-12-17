package handbook.receipts;

import handbook.receipts.DeliveryConfig.Draft;
import handbook.receipts.DeliveryConfig.Sender;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.SpringBootVersion;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Scope;
import org.springframework.core.SpringVersion;

import static org.junit.jupiter.api.Assertions.*;

class ReceiptServiceTest {
    record Selection(Sender standard, @Qualifier("urgent") Sender selected, List<Sender> all) {}
    record Captured(Draft draft) {}

    @Test
    void resolvesPrimaryQualifiedAndCollection() {
        try (var context = new AnnotationConfigApplicationContext(DeliveryConfig.class, Selection.class)) {
            var selected = context.getBean(Selection.class);
            assertSame(context.getBean("email"), selected.standard());
            assertSame(context.getBean("sms"), selected.selected());
            assertEquals(2, selected.all().size());
            assertTrue(selected.all().containsAll(List.of(selected.standard(), selected.selected())));
        }
    }

    @Test
    void directPrototypeIsCapturedButProviderResolvesEachTime() {
        try (var context = new AnnotationConfigApplicationContext(DeliveryConfig.class, Captured.class)) {
            var holder = context.getBean(Captured.class);
            assertSame(holder.draft(), context.getBean(Captured.class).draft());
            var provider = context.getBeanProvider(Draft.class);
            assertNotSame(provider.getObject(), provider.getObject());
        }
    }

    @Test
    void componentScanAndLifecycle() {
        ReceiptService service;
        try (var context = new AnnotationConfigApplicationContext()) {
            context.scan("handbook.receipts");
            context.refresh();
            service = context.getBean(ReceiptService.class);
            assertSame(service, context.getBean(ReceiptService.class));
            assertThrows(IllegalArgumentException.class, () -> service.issue(" "));
            assertEquals("draft 1 email/P7", service.issue("P7"));
            assertEquals("draft 2 email/P8", service.issue("P8"));
            assertEquals("sms/P7", service.alert("P7"));
        }
        assertThrows(IllegalStateException.class, () -> service.issue("P9"));
    }

    @Test
    void separateContextsOwnSeparateSingletons() {
        try (var a = new AnnotationConfigApplicationContext(DeliveryConfig.class);
             var b = new AnnotationConfigApplicationContext(DeliveryConfig.class)) {
            assertNotSame(a.getBean(AtomicInteger.class), b.getBean(AtomicInteger.class));
            assertEquals(1, a.getBean(Draft.class).number());
            assertEquals(1, b.getBean(Draft.class).number());
        }
    }

    @Scope("prototype")
    static class Lease implements AutoCloseable {
        boolean closed;
        @PreDestroy @Override public void close() { closed = true; }
    }

    @Test
    void callerOwnsPrototypeCleanup() {
        Lease lease;
        try (var context = new AnnotationConfigApplicationContext(Lease.class)) {
            lease = context.getBean(Lease.class);
        }
        assertFalse(lease.closed);
        lease.close();
        assertTrue(lease.closed);
    }

    @Test
    void runtimeHasExpectedReleaseLines() {
        assertTrue(Runtime.version().feature() >= 25);
        assertTrue(SpringBootVersion.getVersion().startsWith("3.5."));
        assertTrue(SpringVersion.getVersion().startsWith("6.2."));
        System.out.println("Lab versions | Java " + Runtime.version() + " | Boot "
                + SpringBootVersion.getVersion() + " | Framework " + SpringVersion.getVersion());
    }
}
