package handbook.receipts;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(proxyBeanMethods = false)
public class ReceiptApplication {
    public static void main(String[] args) {
        try (var context = SpringApplication.run(ReceiptApplication.class, args)) {
            var receipts = context.getBean(ReceiptService.class);
            System.out.println(receipts.issue("P7"));
            System.out.println(receipts.issue("P8"));
        }
    }
}
