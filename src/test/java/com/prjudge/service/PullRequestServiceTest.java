package com.prjudge.service;

import com.prjudge.domain.entity.PullRequestRecord;
import com.prjudge.domain.entity.Repository;
import com.prjudge.domain.enums.PrStatus;
import com.prjudge.dto.request.PullRequestIngestRequest;
import com.prjudge.exception.UnauthorizedException;
import com.prjudge.repository.ChangedFileRepository;
import com.prjudge.repository.PullRequestRepository;
import com.prjudge.repository.ScoreReasonRepository;
import com.prjudge.repository.ScoreResultRepository;
import com.prjudge.scoring.ScoringEngine;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class PullRequestServiceTest {

    private final PullRequestRepository pullRequests = mock(PullRequestRepository.class);
    private final ChangedFileRepository changedFiles = mock(ChangedFileRepository.class);
    private final ScoreResultRepository scoreResults = mock(ScoreResultRepository.class);
    private final ScoreReasonRepository scoreReasons = mock(ScoreReasonRepository.class);
    private final RepositoryService repositoryService = mock(RepositoryService.class);
    private final ScoringEngine scoringEngine = mock(ScoringEngine.class);
    private final AuditLogService auditLogService = mock(AuditLogService.class);

    private final com.prjudge.repository.WebhookDeliveryRepository deliveries = mock(com.prjudge.repository.WebhookDeliveryRepository.class);

    private final PullRequestService service = new PullRequestService(
            pullRequests, changedFiles, scoreResults, scoreReasons, repositoryService, scoringEngine, auditLogService, deliveries);

    private Repository repo;
    private PullRequestRecord record;

    private Repository repo(long id) {
        Repository r = Repository.builder().name("repo").owner("owner").active(true).build();
        r.setId(id);
        return r;
    }

    @BeforeEach
    void setUp() {
        repo = repo(5L);
        record = PullRequestRecord.builder()
                .prNumber(1).title("t").status(PrStatus.OPEN).repository(repo).build();
        record.setId(10L);
        when(pullRequests.findById(10L)).thenReturn(Optional.of(record));
    }

    @Test
    void findByIdDeniedWhenNotAccessible() {
        doThrow(new UnauthorizedException("nope")).when(repositoryService).assertAccessible(repo, "outsider");
        assertThrows(UnauthorizedException.class, () -> service.findById(10L, "outsider"));
    }

    @Test
    void findByIdAllowedWhenAccessible() {
        assertEquals(10L, service.findById(10L, "creator").getId());
        verify(repositoryService).assertAccessible(repo, "creator");
    }

    @Test
    void getScoreDeniedWhenNotAccessible() {
        doThrow(new UnauthorizedException("nope")).when(repositoryService).assertAccessible(repo, "outsider");
        assertThrows(UnauthorizedException.class, () -> service.getScore(10L, "outsider"));
        verify(scoreResults, never()).findByPullRequestRecordId(any());
    }

    @Test
    void rescoreDeniedWhenNotAccessible() {
        doThrow(new UnauthorizedException("nope")).when(repositoryService).assertAccessible(repo, "outsider");
        assertThrows(UnauthorizedException.class, () -> service.rescore(10L, "outsider"));
        verify(changedFiles, never()).findByPullRequestRecordId(any());
    }

    @Test
    void ingestDeniedWhenRepositoryNotAccessible() {
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        doThrow(new UnauthorizedException("nope")).when(repositoryService).assertAccessible(repo, "outsider");

        PullRequestIngestRequest request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(99);
        request.setTitle("New PR");

        assertThrows(UnauthorizedException.class, () -> service.ingest(request, "outsider"));
        verify(pullRequests, never()).save(any());
    }

    @Test
    void findAllScopesQueryToAdministratorsNullCreatorId() {
        when(repositoryService.scopeCreatorIdForListing("admin")).thenReturn(null);
        when(pullRequests.findWithFilters(any(), any(), any(), any(), any()))
                .thenReturn(new PageImpl<>(List.of()));

        service.findAll(null, null, null, PageRequest.of(0, 20), "admin");

        verify(pullRequests).findWithFilters(null, null, null, null, PageRequest.of(0, 20));
    }

    @Test
    void findAllScopesQueryToRegularUsersOwnedRepos() {
        when(repositoryService.scopeCreatorIdForListing("creator")).thenReturn(1L);
        when(pullRequests.findWithFilters(any(), any(), any(), any(), any()))
                .thenReturn(new PageImpl<>(List.of()));

        service.findAll(null, null, null, PageRequest.of(0, 20), "creator");

        verify(pullRequests).findWithFilters(null, null, null, 1L, PageRequest.of(0, 20));
    }

    @Test
    void findAllWithExplicitRepositoryIdChecksAccessFirst() {
        when(repositoryService.getOrThrow(5L)).thenReturn(repo);
        doThrow(new UnauthorizedException("nope")).when(repositoryService).assertAccessible(repo, "outsider");

        assertThrows(UnauthorizedException.class,
                () -> service.findAll(5L, null, null, PageRequest.of(0, 20), "outsider"));
        verify(pullRequests, never()).findWithFilters(any(), any(), any(), any(), any());
    }

    @Test
    void overrideRejectsInvalidActorsBeforeReadingOrWritingScores() {
        var users = mock(UserService.class);
        var guard = new RepositoryService(mock(com.prjudge.repository.RepositoryRepository.class), users, auditLogService);
        var guarded = new PullRequestService(pullRequests, changedFiles, scoreResults, scoreReasons,
                guard, scoringEngine, auditLogService, deliveries);
        var owner = com.prjudge.domain.entity.User.builder().username("owner").role("USER").build();
        owner.setId(1L);
        repo.setCreatedBy(owner);
        when(users.findByUsername("owner")).thenReturn(owner);
        when(users.findByUsername("invalid-admin")).thenReturn(
                com.prjudge.domain.entity.User.builder().username("invalid-admin").role("ADMIN").build());
        var request = new com.prjudge.dto.request.ScoreOverrideRequest();
        for (String actor : new String[]{"owner", "invalid-admin", "missing", "", null}) {
            assertThrows(UnauthorizedException.class, () -> guarded.override(10L, request, actor));
        }
        verifyNoInteractions(pullRequests, scoreResults, scoreReasons, auditLogService, scoringEngine);
    }

    private com.prjudge.security.WebhookSignatureVerifier.VerifiedBody verified(String fullName, int number) throws Exception {
        byte[] body = ("{\"action\":\"opened\",\"repository\":{\"full_name\":\"" + fullName
                + "\"},\"pull_request\":{\"number\":" + number + "}}")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var mac = javax.crypto.Mac.getInstance("HmacSHA256");
        mac.init(new javax.crypto.spec.SecretKeySpec("test-secret".getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = "sha256=" + java.util.HexFormat.of().formatHex(mac.doFinal(body));
        return new com.prjudge.security.WebhookSignatureVerifier("test-secret").verifyBody(body, signature).orElseThrow();
    }

    @Test
    void webhookRejectsMissingProofInactiveRepositoryAndMismatchedIdentity() throws Exception {
        var request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(99);
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        assertThrows(UnauthorizedException.class, () -> service.ingestVerifiedWebhook(request, null));
        var wrongRepo = verified("other/repo", 99);
        var wrongNumber = verified("owner/repo", 98);
        assertThrows(UnauthorizedException.class, () -> service.ingestVerifiedWebhook(request, wrongRepo));
        assertThrows(UnauthorizedException.class, () -> service.ingestVerifiedWebhook(request, wrongNumber));
        repo.setActive(false);
        var matching = verified("owner/repo", 99);
        assertThrows(UnauthorizedException.class, () -> service.ingestVerifiedWebhook(request, matching));
        verifyNoInteractions(pullRequests, changedFiles, scoreResults, scoreReasons, scoringEngine, auditLogService, deliveries);
    }

    @Test
    void verifiedMatchingWebhookReachesIngestionWithoutUserAuthorization() throws Exception {
        var request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(99);
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        when(pullRequests.existsByPrNumberAndRepositoryId(99, 5L)).thenReturn(true);
        var matching = verified("owner/repo", 99);
        assertThrows(com.prjudge.exception.ValidationException.class,
                () -> service.ingestVerifiedWebhook(request, matching));
        verify(pullRequests).existsByPrNumberAndRepositoryId(99, 5L);
        verify(repositoryService, never()).assertAccessible(any(), any());
        verify(pullRequests, never()).save(any());
    }

    @Test
    void duplicateDeliveryDoesNotTouchPrScoreOrAudit() throws Exception {
        var request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(99);
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        when(deliveries.claim("duplicate")).thenReturn(0);
        assertNull(service.ingestVerifiedDelivery(request, verified("owner/repo", 99), "duplicate"));
        verify(deliveries).claim("duplicate");
        verifyNoInteractions(pullRequests, changedFiles, scoreResults, scoreReasons, scoringEngine, auditLogService);
    }

    @Test
    void olderVerifiedRevisionDoesNotOverwriteOrRescore() throws Exception {
        record.setGithubUpdatedAt(java.time.Instant.parse("2026-12-21T10:00:00Z"));
        record.setHeadSha("new-head");
        var request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(1);
        request.setGithubUpdatedAt(java.time.Instant.parse("2026-12-21T09:00:00Z"));
        request.setHeadSha("old-head");
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        when(pullRequests.findByPrNumberAndRepositoryId(1, 5L)).thenReturn(Optional.of(record));
        when(deliveries.claim("older")).thenReturn(1);

        assertEquals(10L, service.ingestVerifiedDelivery(request, verified("owner/repo", 1), "older").getId());
        assertEquals("new-head", record.getHeadSha());
        verify(pullRequests, never()).save(any());
        verifyNoInteractions(changedFiles, scoreResults, scoreReasons, scoringEngine, auditLogService);
    }

    @Test
    void equalTimestampReplayDoesNotOverwriteOrRescore() throws Exception {
        record.setGithubUpdatedAt(java.time.Instant.parse("2026-12-21T10:00:00Z"));
        record.setHeadSha("new-head");
        var request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(1);
        request.setGithubUpdatedAt(java.time.Instant.parse("2026-12-21T10:00:00Z"));
        request.setHeadSha("old-head");
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        when(pullRequests.findByPrNumberAndRepositoryId(1, 5L)).thenReturn(Optional.of(record));
        when(deliveries.claim("equal-replay")).thenReturn(1);

        assertEquals(10L, service.ingestVerifiedDelivery(request, verified("owner/repo", 1), "equal-replay").getId());
        assertEquals("new-head", record.getHeadSha());
        verify(pullRequests, never()).save(any());
        verifyNoInteractions(changedFiles, scoreResults, scoreReasons, scoringEngine, auditLogService);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = PrStatus.class, names = {"OPEN", "CLOSED", "MERGED", "DRAFT"})
    void newerVerifiedRevisionUpdatesExistingRecordAndRescores(PrStatus status) throws Exception {
        record.setGithubUpdatedAt(java.time.Instant.parse("2026-12-21T09:00:00Z"));
        record.setHeadSha("old-head");
        var request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(1);
        request.setTitle("Updated title");
        request.setStatus(status);
        record.setStatus(status == PrStatus.OPEN ? PrStatus.CLOSED : PrStatus.OPEN);
        request.setHeadSha("new-head");
        request.setBaseSha("new-base");
        request.setGithubUpdatedAt(java.time.Instant.parse("2026-12-21T10:00:00Z"));
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        when(pullRequests.findByPrNumberAndRepositoryId(1, 5L)).thenReturn(Optional.of(record));
        when(deliveries.claim("newer")).thenReturn(1);
        when(pullRequests.save(record)).thenReturn(record);
        var score = new com.prjudge.domain.entity.ScoreResult();
        score.setId(20L);
        var output = mock(ScoringEngine.ScoringOutput.class);
        when(output.scoreResult()).thenReturn(score);
        when(output.reasons()).thenReturn(List.of());
        when(scoringEngine.score(eq(record), anyList())).thenReturn(output);
        when(scoreResults.save(score)).thenReturn(score);

        assertEquals(10L, service.ingestVerifiedDelivery(request, verified("owner/repo", 1), "newer").getId());
        assertEquals("new-head", record.getHeadSha());
        assertEquals("new-base", record.getBaseSha());
        assertEquals("Updated title", record.getTitle());
        assertEquals(status, record.getStatus());
        assertEquals(request.getGithubUpdatedAt(), record.getGithubUpdatedAt());
        verify(pullRequests).save(record);
        verify(changedFiles).deleteByPullRequestRecordId(10L);
        verify(scoringEngine).score(eq(record), anyList());
    }

    @Test
    void manualIngestionCannotEstablishTrustedRevisionMetadata() {
        var request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(1);
        request.setTitle("Manual");
        request.setStatus(PrStatus.MERGED);
        request.setHeadSha("untrusted-head");
        request.setBaseSha("untrusted-base");
        request.setGithubUpdatedAt(java.time.Instant.parse("2099-01-01T00:00:00Z"));
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        when(pullRequests.save(any(PullRequestRecord.class))).thenAnswer(invocation -> {
            PullRequestRecord saved = invocation.getArgument(0);
            assertNull(saved.getHeadSha());
            assertNull(saved.getBaseSha());
            assertNull(saved.getGithubUpdatedAt());
            saved.setId(11L);
            return saved;
        });
        var score = new com.prjudge.domain.entity.ScoreResult();
        score.setId(20L);
        var output = mock(ScoringEngine.ScoringOutput.class);
        when(output.scoreResult()).thenReturn(score);
        when(output.reasons()).thenReturn(List.of());
        when(scoringEngine.score(any(PullRequestRecord.class), anyList())).thenReturn(output);
        when(scoreResults.save(score)).thenReturn(score);

        assertEquals(11L, service.ingest(request, "creator").getId());
        verify(repositoryService).assertAccessible(repo, "creator");
        verifyNoInteractions(deliveries);
    }

    @Test
    void firstVerifiedSnapshotUpgradesExistingManualRecord() throws Exception {
        assertNull(record.getGithubUpdatedAt());
        assertNull(record.getHeadSha());
        assertNull(record.getBaseSha());
        var request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(1);
        request.setTitle("Updated title");
        request.setStatus(PrStatus.DRAFT);
        record.setStatus(PrStatus.MERGED);
        request.setHeadSha("new-head");
        request.setBaseSha("new-base");
        request.setGithubUpdatedAt(java.time.Instant.parse("2026-12-21T10:00:00Z"));
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        when(pullRequests.findByPrNumberAndRepositoryId(1, 5L)).thenReturn(Optional.of(record));
        when(deliveries.claim("manual-upgrade")).thenReturn(1);
        when(pullRequests.save(record)).thenReturn(record);
        var score = new com.prjudge.domain.entity.ScoreResult();
        score.setId(20L);
        var output = mock(ScoringEngine.ScoringOutput.class);
        when(output.scoreResult()).thenReturn(score);
        when(output.reasons()).thenReturn(List.of());
        when(scoringEngine.score(eq(record), anyList())).thenReturn(output);
        when(scoreResults.save(score)).thenReturn(score);

        assertEquals(10L, service.ingestVerifiedDelivery(request, verified("owner/repo", 1), "manual-upgrade").getId());
        assertEquals("new-head", record.getHeadSha());
        assertEquals("new-base", record.getBaseSha());
        assertEquals("Updated title", record.getTitle());
        assertEquals(PrStatus.DRAFT, record.getStatus());
        assertEquals(request.getGithubUpdatedAt(), record.getGithubUpdatedAt());
        verify(pullRequests).save(record);
        verify(changedFiles).deleteByPullRequestRecordId(10L);
        verify(scoringEngine).score(eq(record), anyList());
    }

    @Test
    void sameTimestampSameRevisionMergeUpdatesExistingRecordAndRescores() throws Exception {
        record.setGithubUpdatedAt(java.time.Instant.parse("2026-12-21T10:00:00Z"));
        record.setHeadSha("new-head");
        record.setBaseSha("new-base");
        var request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(1);
        request.setTitle("Updated title");
        request.setStatus(PrStatus.MERGED);
        record.setStatus(PrStatus.OPEN);
        request.setHeadSha("new-head");
        request.setBaseSha("new-base");
        request.setGithubUpdatedAt(java.time.Instant.parse("2026-12-21T10:00:00Z"));
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        when(pullRequests.findByPrNumberAndRepositoryId(1, 5L)).thenReturn(Optional.of(record));
        when(deliveries.claim("same-time-merge")).thenReturn(1);
        when(pullRequests.save(record)).thenReturn(record);
        var score = new com.prjudge.domain.entity.ScoreResult();
        score.setId(20L);
        var output = mock(ScoringEngine.ScoringOutput.class);
        when(output.scoreResult()).thenReturn(score);
        when(output.reasons()).thenReturn(List.of());
        var file = new com.prjudge.domain.entity.ChangedFile();
        when(changedFiles.findByPullRequestRecordId(10L)).thenReturn(List.of(file));
        when(scoringEngine.score(eq(record), eq(List.of(file)))).thenReturn(output);
        when(scoreResults.save(score)).thenReturn(score);

        assertEquals(10L, service.ingestVerifiedDelivery(request, verified("owner/repo", 1), "same-time-merge").getId());
        assertEquals("new-head", record.getHeadSha());
        assertEquals("new-base", record.getBaseSha());
        assertEquals("Updated title", record.getTitle());
        assertEquals(PrStatus.MERGED, record.getStatus());
        assertEquals(request.getGithubUpdatedAt(), record.getGithubUpdatedAt());
        verify(pullRequests).save(record);
        verify(changedFiles, never()).deleteByPullRequestRecordId(10L);
        verify(changedFiles).findByPullRequestRecordId(10L);
        verify(scoringEngine).score(eq(record), eq(List.of(file)));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = PrStatus.class, names = {"OPEN", "CLOSED", "DRAFT"})
    void equalTimestampCannotUndoMergedRevision(PrStatus status) throws Exception {
        var timestamp = java.time.Instant.parse("2026-12-21T10:00:00Z");
        record.setGithubUpdatedAt(timestamp);
        record.setHeadSha("head");
        record.setBaseSha("base");
        record.setStatus(PrStatus.MERGED);
        var request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(1);
        request.setGithubUpdatedAt(timestamp);
        request.setHeadSha("head");
        request.setBaseSha("base");
        request.setStatus(status);
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        when(pullRequests.findByPrNumberAndRepositoryId(1, 5L)).thenReturn(Optional.of(record));
        when(deliveries.claim("late-transition")).thenReturn(1);

        assertEquals(10L, service.ingestVerifiedDelivery(request, verified("owner/repo", 1), "late-transition").getId());
        assertEquals(PrStatus.MERGED, record.getStatus());
        verify(pullRequests, never()).save(any());
        verifyNoInteractions(changedFiles, scoreResults, scoreReasons, scoringEngine, auditLogService);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = PrStatus.class, names = {"OPEN", "CLOSED", "DRAFT"})
    void newerTimestampCannotUndoMergedRevision(PrStatus status) throws Exception {
        var timestamp = java.time.Instant.parse("2026-12-21T10:00:00Z");
        record.setGithubUpdatedAt(timestamp);
        record.setHeadSha("head");
        record.setBaseSha("base");
        record.setStatus(PrStatus.MERGED);
        var request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(1);
        request.setGithubUpdatedAt(timestamp.plusSeconds(1));
        request.setHeadSha("head");
        request.setBaseSha("base");
        request.setStatus(status);
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        when(pullRequests.findByPrNumberAndRepositoryId(1, 5L)).thenReturn(Optional.of(record));
        when(deliveries.claim("newer-transition")).thenReturn(1);

        assertEquals(10L, service.ingestVerifiedDelivery(request, verified("owner/repo", 1), "newer-transition").getId());
        assertEquals(PrStatus.MERGED, record.getStatus());
        verify(pullRequests, never()).save(any());
        verifyNoInteractions(changedFiles, scoreResults, scoreReasons, scoringEngine, auditLogService);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = PrStatus.class, names = {"OPEN", "CLOSED", "DRAFT"})
    void equalTimestampConflictingNonMergeSnapshotDoesNotGuessOrdering(PrStatus status) throws Exception {
        var timestamp = java.time.Instant.parse("2026-12-21T10:00:00Z");
        record.setGithubUpdatedAt(timestamp);
        record.setHeadSha("head");
        record.setBaseSha("base");
        record.setStatus(status == PrStatus.OPEN ? PrStatus.CLOSED : PrStatus.OPEN);
        var originalStatus = record.getStatus();
        var request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(1);
        request.setGithubUpdatedAt(timestamp);
        request.setHeadSha("head");
        request.setBaseSha("base");
        request.setStatus(status);
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        when(pullRequests.findByPrNumberAndRepositoryId(1, 5L)).thenReturn(Optional.of(record));
        when(deliveries.claim("ambiguous")).thenReturn(1);

        assertEquals(10L, service.ingestVerifiedDelivery(request, verified("owner/repo", 1), "ambiguous").getId());
        assertEquals(originalStatus, record.getStatus());
        verify(pullRequests, never()).save(any());
        verifyNoInteractions(changedFiles, scoreResults, scoreReasons, scoringEngine, auditLogService);
    }

    @Test
    void exactRevisionReplayWithDifferentDeliveryIdDoesNotRescore() throws Exception {
        var timestamp = java.time.Instant.parse("2026-12-21T10:00:00Z");
        record.setGithubUpdatedAt(timestamp);
        record.setHeadSha("head");
        record.setBaseSha("base");
        var request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(1);
        request.setGithubUpdatedAt(timestamp);
        request.setHeadSha("head");
        request.setBaseSha("base");
        request.setStatus(PrStatus.OPEN);
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        when(pullRequests.findByPrNumberAndRepositoryId(1, 5L)).thenReturn(Optional.of(record));
        when(deliveries.claim("distinct-delivery")).thenReturn(1);

        assertEquals(10L, service.ingestVerifiedDelivery(request, verified("owner/repo", 1), "distinct-delivery").getId());
        verify(deliveries).claim("distinct-delivery");
        verify(pullRequests, never()).save(any());
        verifyNoInteractions(changedFiles, scoreResults, scoreReasons, scoringEngine, auditLogService);
    }

    @Test
    void deliveryClaimsAndRevisionLookupFollowRepositoryLock() throws Exception {
        record.setGithubUpdatedAt(java.time.Instant.parse("2026-12-21T10:00:00Z"));
        var request = new PullRequestIngestRequest();
        request.setRepositoryId(5L);
        request.setPrNumber(1);
        request.setGithubUpdatedAt(java.time.Instant.parse("2026-12-21T09:00:00Z"));
        when(repositoryService.getForIngestionOrThrow(5L)).thenReturn(repo);
        when(deliveries.claim("ordered")).thenReturn(1);
        when(pullRequests.findByPrNumberAndRepositoryId(1, 5L)).thenReturn(Optional.of(record));

        service.ingestVerifiedDelivery(request, verified("owner/repo", 1), "ordered");

        var order = inOrder(repositoryService, deliveries, pullRequests);
        order.verify(repositoryService).getForIngestionOrThrow(5L);
        order.verify(deliveries).claim("ordered");
        order.verify(pullRequests).findByPrNumberAndRepositoryId(1, 5L);
        verify(pullRequests, never()).save(any());
    }

    @Test
    void invalidDeliveryIdsAreRejectedBeforeClaim() {
        var request = new PullRequestIngestRequest();
        for (String id : new String[]{null, "", " ", "x".repeat(129)}) {
            assertThrows(com.prjudge.exception.ValidationException.class,
                    () -> service.ingestVerifiedDelivery(request, null, id));
        }
        verifyNoInteractions(deliveries, repositoryService, pullRequests, auditLogService);
    }
}
