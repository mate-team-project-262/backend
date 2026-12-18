package com.team262.moviematch.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.team262.moviematch.AvatarS3TestSupport;
import java.util.UUID;
import com.team262.moviematch.repository.UserRepository;
import com.team262.moviematch.repository.UserAvatarRepository;
import com.team262.moviematch.model.User;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import com.team262.moviematch.service.account.AccountAvatarService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;

@SpringBootTest(properties = {"title.source=stub",
        "spring.liquibase.change-log=classpath:db/changelog/account-h2.yaml",
        "spring.jpa.hibernate.ddl-auto=none",
        "spring.datasource.url=jdbc:h2:mem:accounts;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver",
        "spring.datasource.username=sa", "spring.datasource.password="})
@AutoConfigureMockMvc
class AccountAvatarIntegrationTest extends AvatarS3TestSupport {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired UserRepository users;
    @Autowired UserAvatarRepository records;
    @Autowired PasswordEncoder passwords;
    @Autowired AccountAvatarService avatars;

    @Test
    void uploadsServesAndDeletesAvatar() throws Exception {
        String name = "avatar" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
        MvcResult firstCsrf = mvc.perform(get("/auth/csrf")).andReturn();
        MvcResult registration = mvc.perform(post("/auth/register")
                        .session((MockHttpSession) firstCsrf.getRequest().getSession())
                        .header("X-CSRF-TOKEN", token(firstCsrf))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(new Registration(name + "@example.com",
                                name, "password123"))))
                .andExpect(status().isCreated()).andReturn();
        MockHttpSession session = (MockHttpSession) registration.getRequest().getSession();
        MvcResult renewed = mvc.perform(get("/auth/csrf").session(session)).andReturn();
        String csrf = token(renewed);

        byte[] png = {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
        MockMultipartFile image = new MockMultipartFile("file", "avatar.png", "image/png", png);
        mvc.perform(multipart("/me/avatar").file(image).with(request -> {
                    request.setMethod("PUT");
                    return request;
                }).session(session).header("X-CSRF-TOKEN", csrf))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.avatarUrl").value(org.hamcrest.Matchers.startsWith(
                        "https://test-avatars.s3.amazonaws.com/avatars/")));
        mvc.perform(get("/me").session(session))
                .andExpect(jsonPath("$.avatarUrl").isNotEmpty());
        mvc.perform(get("/me/movie-identity").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.avatarUrl").value(org.hamcrest.Matchers.startsWith(
                        "https://test-avatars.s3.amazonaws.com/avatars/")));
        mvc.perform(get("/me/avatar/image").session(session))
                .andExpect(status().isFound())
                .andExpect(header()
                        .string("Location", org.hamcrest.Matchers.startsWith("https://test-avatars.s3.amazonaws.com/")))
                .andExpect(header()
                        .string("Cache-Control", "no-store"));

        String previousUrl = json.readTree(mvc.perform(get("/me").session(session))
                .andReturn().getResponse().getContentAsString()).get("avatarUrl").asText();
        when(s3.putObject(
                any(PutObjectRequest.class),
                any(RequestBody.class)))
                .thenThrow(S3Exception.builder()
                        .statusCode(503).message("unavailable").build());
        mvc.perform(multipart("/me/avatar").file(image).with(request -> {
                    request.setMethod("PUT");
                    return request;
                }).session(session).header("X-CSRF-TOKEN", csrf))
                .andExpect(status().isBadGateway());
        mvc.perform(get("/me").session(session))
                .andExpect(jsonPath("$.avatarUrl").value(previousUrl));

        MockMultipartFile invalid = new MockMultipartFile("file", "bad.png", "image/png",
                "not an image".getBytes());
        mvc.perform(multipart("/me/avatar").file(invalid).with(request -> {
                    request.setMethod("PUT");
                    return request;
                }).session(session).header("X-CSRF-TOKEN", csrf))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("file"));

        byte[] oversized = new byte[2 * 1024 * 1024 + 1];
        System.arraycopy(png, 0, oversized, 0, png.length);
        mvc.perform(multipart("/me/avatar").file(new MockMultipartFile(
                        "file", "large.png", "image/png", oversized)).with(request -> {
                    request.setMethod("PUT");
                    return request;
                }).session(session).header("X-CSRF-TOKEN", csrf))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("file"));

        mvc.perform(delete("/me/avatar").session(session).header("X-CSRF-TOKEN", csrf))
                .andExpect(status().isNoContent());
        mvc.perform(get("/me").session(session))
                .andExpect(jsonPath("$.avatarUrl").value(org.hamcrest.Matchers.nullValue()));
        mvc.perform(get("/me/avatar/image").session(session))
                .andExpect(status().isNotFound());
    }

    @Test
    void loginAndMeSucceedWhenPresigningFails() throws Exception {
        User user = accountWithAvatar();
        failSigning();
        MockHttpSession session = login(user, true);
        mvc.perform(get("/me").session(session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.avatarUrl").value(org.hamcrest.Matchers.nullValue()));
        mvc.perform(get("/me/avatar/image").session(session))
                .andExpect(status().isBadGateway());
    }

    @Test
    void replacementRollsBackWhenSigningFailsAfterUpload() throws Exception {
        User user = accountWithAvatar();
        MockHttpSession session = login(user, false);
        String csrf = token(mvc.perform(get("/auth/csrf").session(session)).andReturn());
        String oldKey = records.findById(user.getId()).orElseThrow().getObjectKey();
        Long oldVersion = users.findById(user.getId()).orElseThrow().getAvatarVersion();
        clearInvocations(s3, presigner);
        failSigning();

        mvc.perform(multipart("/me/avatar").file(image()).with(request -> {
                    request.setMethod("PUT");
                    return request;
                }).session(session).header("X-CSRF-TOKEN", csrf))
                .andExpect(status().isBadGateway());

        assertThat(records.findById(user.getId()).orElseThrow().getObjectKey()).isEqualTo(oldKey);
        assertThat(users.findById(user.getId()).orElseThrow().getAvatarVersion()).isEqualTo(oldVersion);
        var uploaded = ArgumentCaptor.forClass(PutObjectRequest.class);
        verify(s3).putObject(uploaded.capture(), any(RequestBody.class));
        String newKey = uploaded.getValue().key();
        assertThat(newKey).isNotEqualTo(oldKey);
        verify(presigner).presignGetObject(any(GetObjectPresignRequest.class));
        verify(s3).deleteObject(DeleteObjectRequest.builder().bucket("test-avatars").key(newKey).build());
        verifyNoMoreInteractions(s3, presigner);
    }

    private User accountWithAvatar() {
        String name = "avatar" + UUID.randomUUID().toString().substring(0, 10);
        User user = users.saveAndFlush(new User(name + "@example.com", passwords.encode("password123"), name));
        clearInvocations(presigner);
        avatars.upload(user, image());
        verify(presigner).presignGetObject(any(GetObjectPresignRequest.class));
        return user;
    }

    private MockMultipartFile image() {
        return new MockMultipartFile("file", "avatar.png", "image/png",
                new byte[]{(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a});
    }

    private void failSigning() {
        when(presigner.presignGetObject(any(GetObjectPresignRequest.class)))
                .thenThrow(SdkClientException.create("Signing unavailable"));
    }

    private MockHttpSession login(User user, boolean missingAvatar) throws Exception {
        MvcResult csrf = mvc.perform(get("/auth/csrf")).andReturn();
        var result = mvc.perform(post("/auth/login")
                .session((MockHttpSession) csrf.getRequest().getSession())
                .header("X-CSRF-TOKEN", token(csrf))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(java.util.Map.of(
                        "displayName", user.getDisplayName(), "password", "password123"))))
                .andExpect(status().isOk());
        if (missingAvatar) {
            result.andExpect(jsonPath("$.avatarUrl").value(org.hamcrest.Matchers.nullValue()));
        }
        return (MockHttpSession) result.andReturn().getRequest().getSession();
    }

    private String token(MvcResult result) throws Exception {
        return json.readTree(result.getResponse().getContentAsString()).get("token").asText();
    }

    private record Registration(String email, String displayName, String password) {}
}
