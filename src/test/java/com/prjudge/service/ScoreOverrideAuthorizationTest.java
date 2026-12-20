package com.prjudge.service;

import com.prjudge.domain.entity.*;
import com.prjudge.dto.request.ScoreOverrideRequest;
import com.prjudge.exception.UnauthorizedException;
import com.prjudge.repository.*;
import com.prjudge.scoring.ScoringEngine;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScoreOverrideAuthorizationTest {
    private final PullRequestRepository prs = mock(PullRequestRepository.class);
    private final ScoreResultRepository scores = mock(ScoreResultRepository.class);
    private final ScoreReasonRepository reasons = mock(ScoreReasonRepository.class);
    private final UserService users = mock(UserService.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final RepositoryService repositories = new RepositoryService(mock(RepositoryRepository.class), users, audit);
    private final PullRequestService service = new PullRequestService(prs, mock(ChangedFileRepository.class),
            scores, reasons, repositories, mock(ScoringEngine.class), audit, mock(WebhookDeliveryRepository.class));

    private void setup(Long actorId, String role, User creator) {
        Repository repo = Repository.builder().createdBy(creator).build();
        repo.setId(10L);
        PullRequestRecord pr = PullRequestRecord.builder().repository(repo).build();
        pr.setId(20L);
        when(prs.findById(20L)).thenReturn(Optional.of(pr));
        User actor = User.builder().role(role).build();
        actor.setId(actorId);
        when(users.findByUsername("actor")).thenReturn(actor);
    }

    private User creator() {
        User creator = User.builder().role("USER").build();
        creator.setId(1L);
        return creator;
    }

    private void assertDenied() {
        assertThrows(UnauthorizedException.class, () -> service.override(20L, new ScoreOverrideRequest(), "actor"));
        verifyNoInteractions(prs, scores, reasons, audit);
    }

    @Test void outsiderCannotOverride() {
        setup(2L, "USER", creator());
        assertDenied();
    }

    @Test void missingActorIdCannotOverride() {
        setup(null, "USER", creator());
        assertDenied();
    }

    @Test void missingCreatorCannotOverride() {
        setup(1L, "USER", null);
        assertDenied();
    }

    private void assertAllowed() {
        ScoreResult score = ScoreResult.builder().riskScore(10.0).reviewReadinessScore(90.0).build();
        score.setId(30L);
        when(scores.findByPullRequestRecordId(20L)).thenReturn(Optional.of(score));
        when(scores.save(score)).thenReturn(score);
        when(reasons.findByScoreResultId(30L)).thenReturn(List.of());
        service.override(20L, new ScoreOverrideRequest(), "actor");
        assertTrue(score.isOverridden());
        verify(scores).save(score);
    }

    @Test void creatorCannotOverride() {
        setup(1L, "USER", creator());
        assertDenied();
    }

    @Test void administratorWithoutIdCannotOverride() {
        setup(null, "ADMIN", creator());
        assertDenied();
    }

    @Test void missingRoleCannotOverride() {
        setup(1L, null, creator());
        assertDenied();
    }

    @Test void missingActorCannotOverride() {
        assertDenied();
    }

    @Test void administratorCanOverride() {
        setup(2L, "ADMIN", creator());
        assertAllowed();
    }
}
