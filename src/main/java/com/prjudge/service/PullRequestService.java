package com.prjudge.service;

import com.prjudge.domain.entity.*;
import com.prjudge.domain.enums.AuditAction;
import com.prjudge.domain.enums.PrStatus;
import com.prjudge.domain.enums.RiskCategory;
import com.prjudge.dto.request.ChangedFileDto;
import com.prjudge.dto.request.PullRequestIngestRequest;
import com.prjudge.dto.request.ScoreOverrideRequest;
import com.prjudge.dto.response.PullRequestResponse;
import com.prjudge.dto.response.ScoreResultResponse;
import com.prjudge.exception.ResourceNotFoundException;
import com.prjudge.exception.ValidationException;
import com.prjudge.repository.ChangedFileRepository;
import com.prjudge.repository.PullRequestRepository;
import com.prjudge.repository.ScoreReasonRepository;
import com.prjudge.repository.ScoreResultRepository;
import com.prjudge.scoring.ScoringEngine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class PullRequestService {

    private final PullRequestRepository pullRequestRepository;
    private final ChangedFileRepository changedFileRepository;
    private final ScoreResultRepository scoreResultRepository;
    private final ScoreReasonRepository scoreReasonRepository;
    private final RepositoryService repositoryService;
    private final ScoringEngine scoringEngine;
    private final AuditLogService auditLogService;
    private final com.prjudge.repository.WebhookDeliveryRepository webhookDeliveryRepository;

    @Transactional
    public PullRequestResponse ingest(PullRequestIngestRequest request, String username) {
        Repository repo = repositoryService.getForIngestionOrThrow(request.getRepositoryId());
        repositoryService.assertAccessible(repo, username);
        return ingestAuthorized(request, username, repo, false);
    }

    @Transactional
    public PullRequestResponse ingestVerifiedWebhook(PullRequestIngestRequest request,
            com.prjudge.security.WebhookSignatureVerifier.VerifiedBody verified) {
        if (verified == null) {
            throw new com.prjudge.exception.UnauthorizedException("Verified webhook required");
        }
        Repository repo = repositoryService.getForIngestionOrThrow(request.getRepositoryId());
        if (!repo.isActive() || !verified.matchesRepository(repo.getOwner(), repo.getName(), request.getPrNumber())) {
            throw new com.prjudge.exception.UnauthorizedException("Inactive repository");
        }
        return ingestAuthorized(request, "github-webhook", repo, true);
    }

    @Transactional
    public PullRequestResponse ingestVerifiedDelivery(PullRequestIngestRequest request,
            com.prjudge.security.WebhookSignatureVerifier.VerifiedBody verified, String deliveryId) {
        if (deliveryId == null || deliveryId.isBlank() || deliveryId.length() > 128) {
            throw new ValidationException("Invalid webhook delivery ID");
        }
        if (verified == null) {
            throw new com.prjudge.exception.UnauthorizedException("Verified webhook required");
        }
        Repository repo = repositoryService.getForIngestionOrThrow(request.getRepositoryId());
        if (!repo.isActive() || !verified.matchesRepository(repo.getOwner(), repo.getName(), request.getPrNumber())) {
            throw new com.prjudge.exception.UnauthorizedException("Invalid webhook repository");
        }
        if (webhookDeliveryRepository.claim(deliveryId) == 0) {
            return null;
        }
        return ingestAuthorized(request, "github-webhook", repo, true);
    }

    private PullRequestResponse ingestAuthorized(PullRequestIngestRequest request, String username, Repository repo, boolean verifiedWebhook) {
        PullRequestRecord revision = null;
        // A verified revision must never overwrite a newer GitHub snapshot.
        if (verifiedWebhook && request.getGithubUpdatedAt() != null) {
            var existing = pullRequestRepository.findByPrNumberAndRepositoryId(request.getPrNumber(), repo.getId());
            if (existing.isPresent() && existing.get().getGithubUpdatedAt() != null
                    && existing.get().getStatus() == PrStatus.MERGED
                    && request.getStatus() != PrStatus.MERGED) {
                return toResponse(existing.get());
            }
            if (existing.isPresent() && existing.get().getGithubUpdatedAt() != null
                    && (request.getGithubUpdatedAt().isBefore(existing.get().getGithubUpdatedAt())
                        || (request.getGithubUpdatedAt().equals(existing.get().getGithubUpdatedAt())
                            && !isSameRevisionMerge(existing.get(), request)))) {
                if (request.getGithubUpdatedAt().equals(existing.get().getGithubUpdatedAt())
                        && (!java.util.Objects.equals(request.getHeadSha(), existing.get().getHeadSha())
                            || !java.util.Objects.equals(request.getBaseSha(), existing.get().getBaseSha())
                            || request.getStatus() != existing.get().getStatus())) {
                    log.warn("Ambiguous GitHub revision for repository {} PR #{}; authoritative reconciliation required",
                            repo.getId(), request.getPrNumber());
                }
                return toResponse(existing.get());
            }
            revision = existing.orElse(null);
        }
        if (revision == null && pullRequestRepository.existsByPrNumberAndRepositoryId(request.getPrNumber(), repo.getId())) {
            throw new ValidationException("PR #" + request.getPrNumber() + " already exists for this repository");
        }

        PullRequestRecord pr = PullRequestRecord.builder()
                .prNumber(request.getPrNumber())
                .headSha(verifiedWebhook ? request.getHeadSha() : null)
                .baseSha(verifiedWebhook ? request.getBaseSha() : null)
                .githubUpdatedAt(verifiedWebhook ? request.getGithubUpdatedAt() : null)
                .title(request.getTitle())
                .description(request.getDescription())
                .authorLogin(request.getAuthorLogin())
                .sourceBranch(request.getSourceBranch())
                .targetBranch(request.getTargetBranch())
                .totalAdditions(request.getTotalAdditions() != null ? request.getTotalAdditions() : 0)
                .totalDeletions(request.getTotalDeletions() != null ? request.getTotalDeletions() : 0)
                .changedFilesCount(request.getChangedFilesCount() != null ? request.getChangedFilesCount() : 0)
                .labels(request.getLabels())
                .status(request.getStatus() != null ? request.getStatus() : PrStatus.OPEN)
                .repository(repo)
                .build();

        // Empty webhook file lists are not replacement evidence.
        // Only reuse files when both trusted revision identifiers match.
        boolean preserveFiles = revision != null && verifiedWebhook
                && (request.getChangedFiles() == null || request.getChangedFiles().isEmpty())
                && revision.getHeadSha() != null && revision.getBaseSha() != null
                && revision.getHeadSha().equals(pr.getHeadSha())
                && revision.getBaseSha().equals(pr.getBaseSha());
        if (revision != null) {
            revision.setHeadSha(pr.getHeadSha());
            revision.setBaseSha(pr.getBaseSha());
            revision.setGithubUpdatedAt(pr.getGithubUpdatedAt());
            revision.setTitle(pr.getTitle());
            revision.setDescription(pr.getDescription());
            revision.setAuthorLogin(pr.getAuthorLogin());
            revision.setSourceBranch(pr.getSourceBranch());
            revision.setTargetBranch(pr.getTargetBranch());
            revision.setTotalAdditions(pr.getTotalAdditions());
            revision.setTotalDeletions(pr.getTotalDeletions());
            revision.setChangedFilesCount(pr.getChangedFilesCount());
            revision.setLabels(pr.getLabels());
            revision.setStatus(pr.getStatus());
            if (!preserveFiles) {
                changedFileRepository.deleteByPullRequestRecordId(revision.getId());
            }
            pr = revision;
        }
        PullRequestRecord saved = pullRequestRepository.save(pr);

        List<ChangedFile> changedFiles = new ArrayList<>();
        if (preserveFiles) {
            changedFiles.addAll(changedFileRepository.findByPullRequestRecordId(saved.getId()));
        } else if (request.getChangedFiles() != null) {
            for (ChangedFileDto dto : request.getChangedFiles()) {
                ChangedFile file = ChangedFile.builder()
                        .filePath(dto.getFilePath())
                        .additions(dto.getAdditions() != null ? dto.getAdditions() : 0)
                        .deletions(dto.getDeletions() != null ? dto.getDeletions() : 0)
                        .pullRequestRecord(saved)
                        .build();
                changedFiles.add(changedFileRepository.save(file));
            }
        }

        auditLogService.log(AuditAction.PR_INGESTED, "PullRequestRecord", saved.getId(), username,
                "PR #" + saved.getPrNumber() + " ingested for repo " + repo.getName());

        // Auto-score after ingest
        ScoringEngine.ScoringOutput output = scoringEngine.score(saved, changedFiles);
        persistScore(saved, output, username);

        PullRequestRecord refreshed = pullRequestRepository.findById(saved.getId()).orElse(saved);
        return toResponse(refreshed);
    }

    // A merge is irreversible; unlike reopen/draft changes it can safely break a timestamp tie.
    private boolean isSameRevisionMerge(PullRequestRecord existing, PullRequestIngestRequest request) {
        return request.getStatus() == PrStatus.MERGED
                && existing.getStatus() != PrStatus.MERGED
                && request.getHeadSha() != null
                && request.getBaseSha() != null
                && request.getHeadSha().equals(existing.getHeadSha())
                && request.getBaseSha().equals(existing.getBaseSha());
    }

    @Transactional(readOnly = true)
    public Page<PullRequestResponse> findAll(Long repositoryId, PrStatus status, RiskCategory riskCategory, Pageable pageable, String username) {
        if (repositoryId != null) {
            repositoryService.assertAccessible(repositoryService.getOrThrow(repositoryId), username);
        }
        Long creatorScope = repositoryService.scopeCreatorIdForListing(username);
        return pullRequestRepository.findWithFilters(repositoryId, status, riskCategory, creatorScope, pageable)
                .map(this::toResponse);
    }

    @Transactional(readOnly = true)
    public PullRequestResponse findById(Long id, String username) {
        PullRequestRecord pr = getOrThrow(id);
        repositoryService.assertAccessible(pr.getRepository(), username);
        return toResponse(pr);
    }

    @Transactional
    public ScoreResultResponse rescore(Long id, String username) {
        PullRequestRecord pr = getOrThrow(id);
        repositoryService.assertAccessible(pr.getRepository(), username);
        List<ChangedFile> files = changedFileRepository.findByPullRequestRecordId(id);

        ScoringEngine.ScoringOutput output = scoringEngine.score(pr, files);
        ScoreResult saved = persistScore(pr, output, username);
        return toScoreResponse(saved);
    }

    @Transactional
    public ScoreResultResponse override(Long id, ScoreOverrideRequest request, String username) {
        repositoryService.requireAdministrator(username);
        getOrThrow(id);
        ScoreResult score = scoreResultRepository.findByPullRequestRecordId(id)
                .orElseThrow(() -> new ResourceNotFoundException("ScoreResult for PR", id));
        score.setOverridden(true);
        score.setOverrideNote(request.getOverrideNote());
        ScoreResult saved = scoreResultRepository.save(score);

        auditLogService.log(AuditAction.SCORE_OVERRIDDEN, "ScoreResult", saved.getId(), username,
                "Override note: " + request.getOverrideNote());

        return toScoreResponse(saved);
    }

    @Transactional(readOnly = true)
    public ScoreResultResponse getScore(Long id, String username) {
        PullRequestRecord pr = getOrThrow(id);
        repositoryService.assertAccessible(pr.getRepository(), username);
        ScoreResult score = scoreResultRepository.findByPullRequestRecordId(id)
                .orElseThrow(() -> new ResourceNotFoundException("Score for PR", id));
        return toScoreResponse(score);
    }

    private ScoreResult persistScore(PullRequestRecord pr, ScoringEngine.ScoringOutput output, String username) {
        ScoreResult score = output.scoreResult();
        // Reuse the current score row until append-only revision history is introduced.
        var previous = scoreResultRepository.findByPullRequestRecordId(pr.getId());
        if (previous.isPresent()) {
            ScoreResult current = previous.get();
            scoreReasonRepository.deleteByScoreResultId(current.getId());
            current.setRiskScore(score.getRiskScore());
            current.setReviewReadinessScore(score.getReviewReadinessScore());
            current.setRiskCategory(score.getRiskCategory());
            current.setMergeRecommendation(score.getMergeRecommendation());
            current.setOverridden(false);
            current.setOverrideNote(null);
            score = current;
        }
        score.setPullRequestRecord(pr);
        ScoreResult savedScore = scoreResultRepository.save(score);

        for (ScoreReason reason : output.reasons()) {
            reason.setScoreResult(savedScore);
            scoreReasonRepository.save(reason);
        }

        auditLogService.log(AuditAction.SCORE_CALCULATED, "PullRequestRecord", pr.getId(), username,
                "Risk: " + savedScore.getRiskScore() + ", Readiness: " + savedScore.getReviewReadinessScore());

        pr.setScoreResult(savedScore);
        return savedScore;
    }

    public PullRequestRecord getOrThrow(Long id) {
        return pullRequestRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("PullRequest", id));
    }

    private PullRequestResponse toResponse(PullRequestRecord pr) {
        ScoreResultResponse scoreResponse = null;
        if (pr.getScoreResult() != null) {
            scoreResponse = toScoreResponse(pr.getScoreResult());
        }
        return PullRequestResponse.builder()
                .id(pr.getId())
                .prNumber(pr.getPrNumber())
                .title(pr.getTitle())
                .description(pr.getDescription())
                .authorLogin(pr.getAuthorLogin())
                .sourceBranch(pr.getSourceBranch())
                .targetBranch(pr.getTargetBranch())
                .totalAdditions(pr.getTotalAdditions())
                .totalDeletions(pr.getTotalDeletions())
                .changedFilesCount(pr.getChangedFilesCount())
                .labels(pr.getLabels())
                .status(pr.getStatus())
                .repositoryId(pr.getRepository().getId())
                .repositoryName(pr.getRepository().getName())
                .scoreResult(scoreResponse)
                .createdAt(pr.getCreatedAt())
                .updatedAt(pr.getUpdatedAt())
                .build();
    }

    private ScoreResultResponse toScoreResponse(ScoreResult score) {
        List<com.prjudge.dto.response.ScoreReasonResponse> reasons =
                scoreReasonRepository.findByScoreResultId(score.getId()).stream()
                        .map(r -> com.prjudge.dto.response.ScoreReasonResponse.builder()
                                .id(r.getId())
                                .reasonCode(r.getReasonCode())
                                .description(r.getDescription())
                                .impactScore(r.getImpactScore())
                                .positive(r.isPositive())
                                .build())
                        .toList();

        return ScoreResultResponse.builder()
                .id(score.getId())
                .riskScore(score.getRiskScore())
                .reviewReadinessScore(score.getReviewReadinessScore())
                .riskCategory(score.getRiskCategory())
                .mergeRecommendation(score.getMergeRecommendation())
                .overridden(score.isOverridden())
                .overrideNote(score.getOverrideNote())
                .reasons(reasons)
                .createdAt(score.getCreatedAt())
                .updatedAt(score.getUpdatedAt())
                .build();
    }
}
