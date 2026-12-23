package com.team262.moviematch.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.team262.moviematch.model.PasswordResetToken;
import com.team262.moviematch.model.User;
import com.team262.moviematch.repository.PasswordResetTokenRepository;
import com.team262.moviematch.repository.UserRepository;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.http.MediaType;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(properties = {"title.source=stub",
        "spring.liquibase.change-log=classpath:db/changelog/account-h2.yaml",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.datasource.url=jdbc:h2:mem:accounts;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "management.health.mail.enabled=false"})
@AutoConfigureMockMvc
@Import(PasswordResetIntegrationTest.MailExecutorConfiguration.class)
class PasswordResetIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired PasswordResetTokenRepository resetTokens;
    @MockitoBean JavaMailSender mailSender;

    @TestConfiguration(proxyBeanMethods = false)
    static class MailExecutorConfiguration {
        @Bean
        SyncTaskExecutor taskExecutor() {
            return new SyncTaskExecutor();
        }
    }

    @Test
    void resetsPasswordWithEmailedLinkAndRevokesOldSession() throws Exception {
        String name = "reset" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String email = name + "@example.com";
        String oldPassword = "password123";
        String newPassword = "newPassword456";

        MvcResult registrationCsrf = mvc.perform(get("/auth/csrf"))
                .andExpect(status().isOk()).andReturn();
        MvcResult registration = mvc.perform(post("/auth/register")
                        .session((MockHttpSession) registrationCsrf.getRequest().getSession())
                        .header("X-CSRF-TOKEN", csrf(registrationCsrf))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new RegisterBody(email, name, oldPassword))))
                .andExpect(status().isCreated()).andReturn();
        MockHttpSession oldSession = (MockHttpSession) registration.getRequest().getSession();

        MvcResult resetCsrf = mvc.perform(get("/auth/csrf"))
                .andExpect(status().isOk()).andReturn();
        MockHttpSession anonymousSession = (MockHttpSession) resetCsrf.getRequest().getSession();
        String csrf = csrf(resetCsrf);
        mvc.perform(post("/auth/forgot-password").session(anonymousSession)
                        .header("X-CSRF-TOKEN", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new EmailBody(email))))
                .andExpect(status().isAccepted());

        ArgumentCaptor<SimpleMailMessage> mail = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender, timeout(5000)).send(mail.capture());
        String body = mail.getValue().getText();
        assertThat(body).isNotNull();
        String token = body.split("\\?token=", 2)[1].split("\\s", 2)[0];

        Long userId = users.findByEmail(email).orElseThrow().getId();
        List<PasswordResetToken> storedTokens = resetTokens.findAll();
        PasswordResetToken storedToken = storedTokens.stream()
                .filter(candidate -> candidate.getUserId().equals(userId))
                .findFirst().orElseThrow();
        assertThat(storedToken.getTokenHash()).isNotEqualTo(token);

        mvc.perform(get("/auth/reset-password/check").param("token", token))
                .andExpect(status().isNoContent());
        mvc.perform(post("/auth/reset-password").session(anonymousSession)
                        .header("X-CSRF-TOKEN", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new ResetBody(token, newPassword))))
                .andExpect(status().isNoContent());

        mvc.perform(get("/me").session(oldSession)).andExpect(status().isUnauthorized());
        assertThat(resetTokens.findById(storedToken.getId())).isEmpty();
        login(name, oldPassword).andExpect(status().isUnauthorized());
        login(name, newPassword).andExpect(status().isOk());
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void concurrentRequestsShareOneCooldown(boolean registered) throws Exception {
        String name = "limit" + UUID.randomUUID().toString().substring(0, 8);
        String email = name + "@example.com";
        if (registered) {
            users.save(new User(email, "unused", name));
        }
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return forgot(email, name + "-a");
            });
            var second = pool.submit(() -> {
                start.await(10, TimeUnit.SECONDS);
                return forgot(email.toUpperCase(Locale.ROOT), name + "-b");
            });
            var responses = List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS));
            assertThat(responses).extracting(response -> response.getStatus())
                    .containsExactlyInAnyOrder(202, 429);
            for (var response : responses) {
                if (response.getStatus() == 429) {
                    assertThat(Long.parseLong(response.getHeader("Retry-After"))).isBetween(1L, 60L);
                    assertThat(json.readTree(response.getContentAsString()).get("code").asText())
                            .isEqualTo("TOO_MANY_REQUESTS");
                } else {
                    assertThat(response.getContentAsString()).contains("If an account with this email exists");
                }
            }
        }
        assertThat(resetTokens.findAll().stream().filter(token ->
                users.findByEmail(email).map(user -> user.getId().equals(token.getUserId())).orElse(false))
                .count()).isEqualTo(registered ? 1 : 0);
        verify(mailSender, times(registered ? 1 : 0)).send(any(SimpleMailMessage.class));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void rejectedIpDoesNotConsumeEmailCooldown(boolean registered) throws Exception {
        String name = "ip" + UUID.randomUUID().toString().substring(0, 8);
        String email = name + "@example.com";
        if (registered) {
            users.save(new User(email, "unused", name));
        }
        assertThat(forgot(name + "-other@example.com", name + "-a").getStatus()).isEqualTo(202);

        var rejected = forgot(email, name + "-a");
        assertThat(rejected.getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(rejected.getHeader("Retry-After"))).isBetween(1L, 11L);
        verify(mailSender, times(0)).send(any(SimpleMailMessage.class));

        assertThat(forgot(email, name + "-b").getStatus()).isEqualTo(202);
        var repeated = forgot(email, name + "-b");
        assertThat(repeated.getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(repeated.getHeader("Retry-After"))).isBetween(50L, 60L);
        assertThat(json.readTree(repeated.getContentAsString()).get("code").asText())
                .isEqualTo("TOO_MANY_REQUESTS");
        verify(mailSender, times(registered ? 1 : 0)).send(any(SimpleMailMessage.class));
    }

    private MockHttpServletResponse forgot(String email, String ip) throws Exception {
        MvcResult token = mvc.perform(get("/auth/csrf")).andReturn();
        return mvc.perform(post("/auth/forgot-password")
                .with(request -> { request.setRemoteAddr(ip); return request; })
                .session((MockHttpSession) token.getRequest().getSession())
                .header("X-CSRF-TOKEN", csrf(token)).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new EmailBody(email)))).andReturn().getResponse();
    }

    private String csrf(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString()).get("token").asText();
    }

    private org.springframework.test.web.servlet.ResultActions login(String name, String password)
            throws Exception {
        MvcResult csrfResult = mvc.perform(get("/auth/csrf"))
                .andExpect(status().isOk()).andReturn();
        return mvc.perform(post("/auth/login")
                .session((MockHttpSession) csrfResult.getRequest().getSession())
                .header("X-CSRF-TOKEN", csrf(csrfResult))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(new LoginBody(name, password))));
    }

    private record RegisterBody(String email, String displayName, String password) {}
    private record EmailBody(String email) {}
    private record ResetBody(String token, String newPassword) {}
    private record LoginBody(String displayName, String password) {}
}
