package handbook.sales;

import jakarta.persistence.*;
import java.util.ArrayList;
import java.util.List;

@Entity
public class Sale {
    @Id @GeneratedValue(strategy = GenerationType.SEQUENCE)
    private Long id;
    @Version
    private Long version;
    @Column(nullable = false)
    private String destination;
    @OneToMany(mappedBy = "sale", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<SaleLine> lines = new ArrayList<>();

    protected Sale() {}

    public Sale(String destination) {
        redirect(destination);
    }

    public void redirect(String destination) {
        if (destination == null || destination.isBlank()) throw new IllegalArgumentException();
        this.destination = destination;
    }

    public void add(String sku) {
        lines.add(new SaleLine(this, sku));
    }

    public void removeFirst() {
        lines.removeFirst().unlink();
    }

    public Long id() { return id; }
    public Long version() { return version; }
    public String destination() { return destination; }
    public int lineCount() { return lines.size(); }
}
