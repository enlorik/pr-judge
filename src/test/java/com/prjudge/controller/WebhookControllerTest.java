package com.prjudge.controller;

import com.prjudge.repository.RepositoryRepository;
import com.prjudge.security.WebhookSignatureVerifier;
import com.prjudge.security.JwtTokenProvider;
import com.prjudge.security.UserDetailsServiceImpl;
import com.prjudge.service.PullRequestService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.mapping.JpaMetamodelMappingContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.http.MediaType;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(controllers = WebhookController.class, properties = "GITHUB_WEBHOOK_SECRET=test-only-secret")
@Import({WebhookSignatureVerifier.class, com.prjudge.config.SecurityConfig.class})
@MockBean(JpaMetamodelMappingContext.class)
class WebhookControllerTest {
    @Autowired MockMvc mvc;
    @MockBean PullRequestService service;
    @MockBean RepositoryRepository repositories;
    @MockBean JwtTokenProvider jwtTokenProvider;
    @MockBean UserDetailsServiceImpl userDetailsService;

    private String sign(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("test-only-secret".getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    @Test void unsignedRequestIsRejectedBeforeParsing() throws Exception {
        mvc.perform(post("/api/webhooks/github").contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Event", "pull_request").content("not json"))
                .andExpect(status().isForbidden()).andExpect(content().string("Invalid webhook signature"));
        verifyNoInteractions(service, repositories);
    }

    @Test void alteredBodyIsRejected() throws Exception {
        mvc.perform(post("/api/webhooks/github").contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Event", "pull_request")
                .header("X-Hub-Signature-256", sign("{}")).content("{ }"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(service, repositories);
    }

    @Test void signedPingIsAcceptedWithoutLogin() throws Exception {
        String body = "{ \"zen\": \"hello\" }";
        mvc.perform(post("/api/webhooks/github").contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Event", "ping")
                .header("X-Hub-Signature-256", sign(body)).content(body))
                .andExpect(status().isOk()).andExpect(content().string("Event ignored: ping"));
        verifyNoInteractions(service, repositories);
    }

    @Test void signedMalformedPullRequestReturnsGenericError() throws Exception {
        String body = "{";
        mvc.perform(post("/api/webhooks/github").contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Event", "pull_request")
                .header("X-Hub-Signature-256", sign(body)).content(body))
                .andExpect(status().isBadRequest()).andExpect(content().string("Unable to process webhook"));
        verifyNoInteractions(service, repositories);
    }

    private static final String PR_BODY = """
            {"action":"opened","repository":{"full_name":"owner/repo"},
             "pull_request":{"number":42,"title":"Test","state":"open"}}
            """;

    @Test void signedRegisteredEventUsesVerifiedIngestion() throws Exception {
        var repo = com.prjudge.domain.entity.Repository.builder().owner("owner").name("repo").active(true).build();
        repo.setId(5L);
        org.mockito.Mockito.when(repositories.findByOwnerAndNameAndActiveTrue("owner", "repo"))
                .thenReturn(java.util.Optional.of(repo));
        mvc.perform(post("/api/webhooks/github").contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Event", "pull_request")
                .header("X-GitHub-Delivery", "delivery-42")
                .header("X-Hub-Signature-256", sign(PR_BODY)).content(PR_BODY))
                .andExpect(status().isOk());
        org.mockito.Mockito.verify(service).ingestVerifiedDelivery(
                org.mockito.ArgumentMatchers.argThat(request -> request.getRepositoryId().equals(5L)
                        && request.getPrNumber().equals(42)),
                org.mockito.ArgumentMatchers.argThat(body -> body.matchesRepository("owner", "repo", 42)),
                org.mockito.ArgumentMatchers.eq("delivery-42"));
        org.mockito.Mockito.verify(service, org.mockito.Mockito.never()).ingest(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test void duplicateDeliveryIsAcknowledged() throws Exception {
        var repo = com.prjudge.domain.entity.Repository.builder().owner("owner").name("repo").active(true).build();
        repo.setId(5L);
        org.mockito.Mockito.when(repositories.findByOwnerAndNameAndActiveTrue("owner", "repo"))
                .thenReturn(java.util.Optional.of(repo));
        org.mockito.Mockito.when(service.ingestVerifiedDelivery(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("delivery-42"))).thenReturn(null);
        mvc.perform(post("/api/webhooks/github").contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Event", "pull_request")
                .header("X-GitHub-Delivery", "delivery-42")
                .header("X-Hub-Signature-256", sign(PR_BODY)).content(PR_BODY))
                .andExpect(status().isOk()).andExpect(content().string("Delivery already processed"));
    }

    @Test void signedUnregisteredOrInactiveEventDoesNotIngest() throws Exception {
        org.mockito.Mockito.when(repositories.findByOwnerAndNameAndActiveTrue("owner", "repo"))
                .thenReturn(java.util.Optional.empty());
        mvc.perform(post("/api/webhooks/github").contentType(MediaType.APPLICATION_JSON)
                .header("X-GitHub-Event", "pull_request")
                .header("X-GitHub-Delivery", "delivery-42")
                .header("X-Hub-Signature-256", sign(PR_BODY)).content(PR_BODY))
                .andExpect(status().isOk()).andExpect(content().string("Repository not registered: owner/repo"));
        verifyNoInteractions(service);
    }
}
