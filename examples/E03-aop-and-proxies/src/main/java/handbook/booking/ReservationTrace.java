package handbook.booking;

import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Pointcut;

@Aspect
public class ReservationTrace {
    private final ConcurrentLinkedQueue<String> events = new ConcurrentLinkedQueue<>();

    @Pointcut("execution(int handbook.booking.Seats.reserve(int))")
    public void reservation() {}

    @Around("reservation()")
    public Object observe(ProceedingJoinPoint call) throws Throwable {
        events.add("enter");
        try {
            Object result = call.proceed();
            events.add("return");
            return result;
        } catch (Throwable failure) {
            events.add("throw");
            throw failure;
        } finally {
            events.add("exit");
        }
    }

    public List<String> snapshot() {
        return List.copyOf(events);
    }
}
