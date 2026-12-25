package com.prjudge.service;

import com.prjudge.domain.entity.Repository;
import com.prjudge.domain.entity.User;
import com.prjudge.domain.enums.AuditAction;
import com.prjudge.dto.request.RepositoryRequest;
import com.prjudge.dto.response.RepositoryResponse;
import com.prjudge.exception.ResourceNotFoundException;
import com.prjudge.exception.UnauthorizedException;
import com.prjudge.repository.RepositoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
public class RepositoryService {

    private final RepositoryRepository repositoryRepository;
    private final UserService userService;
    private final AuditLogService auditLogService;

    @Transactional
    public RepositoryResponse create(RepositoryRequest request, String username) {
        User user = requireActor(username);
        Repository repo = Repository.builder()
                .name(request.getName())
                .owner(request.getOwner())
                .githubUrl(request.getGithubUrl())
                .description(request.getDescription())
                .active(request.isActive())
                .createdBy(user)
                .build();
        Repository saved = repositoryRepository.save(repo);
        auditLogService.log(AuditAction.REPOSITORY_REGISTERED, "Repository", saved.getId(), username,
                "Repository created: " + saved.getName());
        return toResponse(saved);
    }

    @Transactional(readOnly = true)
    public List<RepositoryResponse> findAll(String username) {
        User actor = requireActor(username);
        List<Repository> visible = "ADMIN".equals(actor.getRole())
                ? repositoryRepository.findByActiveTrue()
                : repositoryRepository.findByCreatedByIdAndActiveTrue(actor.getId());
        return visible.stream()
                .map(this::toResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public RepositoryResponse findById(Long id, String username) {
        Repository repo = getOrThrow(id);
        requireAccessPermission(repo, username);
        return toResponse(repo);
    }

    @Transactional
    public RepositoryResponse update(Long id, RepositoryRequest request, String username) {
        Repository repo = getOrThrow(id);
        requireAccessPermission(repo, username);
        repo.setName(request.getName());
        repo.setOwner(request.getOwner());
        repo.setGithubUrl(request.getGithubUrl());
        repo.setDescription(request.getDescription());
        repo.setActive(request.isActive());
        return toResponse(repositoryRepository.save(repo));
    }

    @Transactional
    public void delete(Long id, String username) {
        Repository repo = getOrThrow(id);
        requireAccessPermission(repo, username);
        repo.setActive(false);
        repositoryRepository.save(repo);
        log.info("Repository {} soft-deleted by {}", id, username);
    }

    private User requireActor(String username) {
        if (username == null || username.isBlank()) {
            throw new UnauthorizedException("Repository access is not permitted");
        }
        User actor;
        try {
            actor = userService.findByUsername(username);
        } catch (ResourceNotFoundException ex) {
            throw new UnauthorizedException("Repository access is not permitted");
        }
        if (actor == null || actor.getId() == null
                || !("ADMIN".equals(actor.getRole()) || "USER".equals(actor.getRole()))) {
            throw new UnauthorizedException("Repository access is not permitted");
        }
        return actor;
    }

    void requireAdministrator(String username) {
        User actor = requireActor(username);
        if (!"ADMIN".equals(actor.getRole())) {
            throw new UnauthorizedException("Score override requires administrator access");
        }
    }

    void requireAccessPermission(Repository repo, String username) {
        User actor = requireActor(username);
        if ("ADMIN".equals(actor.getRole())) {
            return;
        }
        if (repo.getCreatedBy() == null
                || !actor.getId().equals(repo.getCreatedBy().getId())) {
            throw new UnauthorizedException("Repository access is not permitted");
        }
    }

    /**
     * Allows other services (e.g. PullRequestService) to enforce the same
     * creator-or-admin access rule on a repository they already loaded.
     */
    public void assertAccessible(Repository repo, String username) {
        requireAccessPermission(repo, username);
    }

    /**
     * Returns the repository-owner id that listings for this user should be scoped to,
     * or null if the user is an admin and should see everything.
     */
    public Long scopeCreatorIdForListing(String username) {
        User actor = requireActor(username);
        if ("ADMIN".equals(actor.getRole())) {
            return null;
        }
        return actor.getId();
    }

    /** Acquire the repository row lock inside the caller's ingestion transaction. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public Repository getForIngestionOrThrow(Long id) {
        return repositoryRepository.findByIdForIngestion(id)
                .orElseThrow(() -> new ResourceNotFoundException("Repository", id));
    }

    public Repository getOrThrow(Long id) {
        return repositoryRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Repository", id));
    }

    private RepositoryResponse toResponse(Repository r) {
        return RepositoryResponse.builder()
                .id(r.getId())
                .name(r.getName())
                .owner(r.getOwner())
                .githubUrl(r.getGithubUrl())
                .description(r.getDescription())
                .active(r.isActive())
                .createdByUsername(r.getCreatedBy().getUsername())
                .createdAt(r.getCreatedAt())
                .updatedAt(r.getUpdatedAt())
                .build();
    }
}
