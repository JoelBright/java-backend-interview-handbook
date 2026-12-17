package handbook.upgrade;

import jakarta.validation.Validator;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(classes = UpgradeTest.Config.class)
@AutoConfigureMockMvc
class UpgradeTest {
    @SpringBootConfiguration
    @EnableAutoConfiguration(exclude = UserDetailsServiceAutoConfiguration.class)
    @Import({Rules.class, Routes.class})
    static class Config {}

    @RestController
    static class Routes {
        @GetMapping("/status")
        String statusText() { return "ready"; }

        @GetMapping("/internal")
        String internal() { return "private"; }
    }

    @Autowired MockMvc mvc;
    @Autowired Validator validator;
    @Autowired Rules rules;

    @Test
    void publicPath() throws Exception {
        mvc.perform(get("/status")).andExpect(status().isOk()).andExpect(content().string("ready"));
    }

    @Test
    void protectedPath() throws Exception {
        mvc.perform(get("/internal")).andExpect(status().isForbidden());
    }

    @Test
    void providerSeesConstraints() {
        var errors = validator.validate(new Rules.Command(" ", 0));
        assertThat(errors.stream().map(v -> v.getPropertyPath().toString()).collect(Collectors.toSet()))
                .isEqualTo(Set.of("code", "quantity"));
        assertThat(validator.validate(new Rules.Command("ABC", 1))).isEmpty();
    }

    @Test
    void packages() {
        assertThat(rules.apiTypes()).extracting(Class::getName)
                .containsExactlyInAnyOrder("jakarta.validation.constraints.NotBlank", "javax.crypto.Mac");
    }
}
