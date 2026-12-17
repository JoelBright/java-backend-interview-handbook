package handbook.sales;

import java.util.List;
import java.util.Optional;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

public interface Sales extends JpaRepository<Sale, Long> {
    @Query("select s from Sale s order by s.id")
    List<Sale> roots();

    @Query("select s from Sale s left join fetch s.lines order by s.id")
    List<Sale> details();

    @Query("""
            select new handbook.sales.Summary(s.id, s.destination, count(l.id))
            from Sale s left join s.lines l
            group by s.id, s.destination order by s.id
            """)
    List<Summary> summaries();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Sale s where s.id = :id")
    Optional<Sale> forUpdate(@Param("id") long id);
}
