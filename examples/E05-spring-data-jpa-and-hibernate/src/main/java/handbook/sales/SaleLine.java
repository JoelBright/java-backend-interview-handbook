package handbook.sales;

import jakarta.persistence.*;

@Entity
public class SaleLine {
    @Id @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "sale_id", nullable = false)
    private Sale sale;
    @Column(nullable = false)
    private String sku;

    protected SaleLine() {}

    SaleLine(Sale sale, String sku) {
        if (sku == null || sku.isBlank()) throw new IllegalArgumentException();
        this.sale = sale;
        this.sku = sku;
    }

    void unlink() { sale = null; }
}
