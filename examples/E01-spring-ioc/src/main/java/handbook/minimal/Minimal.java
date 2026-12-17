package handbook.minimal;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

public class Minimal {
    record Greeting(String prefix) {
        String greet(String name) { return prefix + " " + name; }
    }

    @Configuration(proxyBeanMethods = false)
    static class Wiring {
        @Bean String prefix() { return "Hello"; }
        @Bean Greeting greeting(String prefix) { return new Greeting(prefix); }
    }

    public static void main(String[] args) {
        try (var context = new AnnotationConfigApplicationContext(Wiring.class)) {
            System.out.println(context.getBean(Greeting.class).greet("Spring"));
        }
    }
}
