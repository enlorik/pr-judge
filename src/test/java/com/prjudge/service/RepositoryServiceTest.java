package com.prjudge.service;

import com.prjudge.domain.entity.Repository;
import com.prjudge.domain.entity.User;
import com.prjudge.dto.request.RepositoryRequest;
import com.prjudge.exception.UnauthorizedException;
import com.prjudge.repository.RepositoryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class RepositoryServiceTest {
    private final RepositoryRepository repositories = mock(RepositoryRepository.class);
    private final UserService users = mock(UserService.class);
    private final RepositoryService service = new RepositoryService(
            repositories, users, mock(AuditLogService.class));
    private Repository repository;
    private RepositoryRequest request;

    private User user(long id, String username, String role) {
        User user = User.builder().username(username).role(role).build();
        user.setId(id);
        return user;
    }

    @BeforeEach
    void setUp() {
        repository = Repository.builder().name("original").owner("github-owner")
                .createdBy(user(1L, "creator", "USER")).active(true).build();
        repository.setId(10L);
        request = new RepositoryRequest();
        request.setName("changed");
        request.setOwner("other-owner");
        when(repositories.findById(10L)).thenReturn(Optional.of(repository));
        when(users.findByUsername("creator")).thenReturn(user(1L, "creator", "USER"));
        when(users.findByUsername("outsider")).thenReturn(user(2L, "outsider", "USER"));
        when(users.findByUsername("admin")).thenReturn(user(3L, "admin", "ADMIN"));
        lenient().when(repositories.save(repository)).thenReturn(repository);
    }

    @Test
    void outsiderCannotUpdateEvenWhenClaimingOwnership() {
        request.setOwner("outsider");
        assertThrows(UnauthorizedException.class, () -> service.update(10L, request, "outsider"));
        assertEquals("original", repository.getName());
        assertEquals("github-owner", repository.getOwner());
        assertTrue(repository.isActive());
        verify(repositories, never()).save(any());
    }

    @Test
    void outsiderCannotDelete() {
        assertThrows(UnauthorizedException.class, () -> service.delete(10L, "outsider"));
        assertTrue(repository.isActive());
        verify(repositories, never()).save(any());
    }

    @Test
    void creatorCanUpdateAndDelete() {
        service.update(10L, request, "creator");
        assertEquals("changed", repository.getName());
        service.delete(10L, "creator");
        assertFalse(repository.isActive());
        verify(repositories, times(2)).save(repository);
    }

    @Test
    void administratorCanUpdateAndDelete() {
        service.update(10L, request, "admin");
        assertEquals("changed", repository.getName());
        service.delete(10L, "admin");
        assertFalse(repository.isActive());
        verify(repositories, times(2)).save(repository);
    }

    @Test
    void missingActorIdFailsClosed() {
        when(users.findByUsername("outsider")).thenReturn(
                User.builder().username("outsider").role("USER").build());
        assertThrows(UnauthorizedException.class, () -> service.delete(10L, "outsider"));
        assertTrue(repository.isActive());
        verify(repositories, never()).save(any());
    }
    @Test
    void outsiderCannotReadRepository() {
        assertThrows(UnauthorizedException.class, () -> service.findById(10L, "outsider"));
    }

    @Test
    void creatorAndAdministratorCanReadRepository() {
        assertEquals(10L, service.findById(10L, "creator").getId());
        assertEquals(10L, service.findById(10L, "admin").getId());
    }

    @Test
    void regularUserListingIsScopedToCreator() {
        when(repositories.findByCreatedByIdAndActiveTrue(2L)).thenReturn(List.of());
        assertTrue(service.findAll("outsider").isEmpty());
        verify(repositories, never()).findByActiveTrue();
    }

    @Test
    void administratorCanListAllActiveRepositories() {
        when(repositories.findByActiveTrue()).thenReturn(List.of(repository));
        assertEquals(1, service.findAll("admin").size());
    }

    @Test
    void missingActorIdCannotListRepositories() {
        when(users.findByUsername("outsider")).thenReturn(
                User.builder().username("outsider").role("USER").build());
        assertThrows(UnauthorizedException.class, () -> service.findAll("outsider"));
        verify(repositories, never()).findByActiveTrue();
        verify(repositories, never()).findByCreatedByIdAndActiveTrue(any());
    }
    private void assertInvalidActorDenied(String username) {
        assertThrows(UnauthorizedException.class, () -> service.create(request, username));
        assertThrows(UnauthorizedException.class, () -> service.findAll(username));
        assertThrows(UnauthorizedException.class, () -> service.scopeCreatorIdForListing(username));
        assertThrows(UnauthorizedException.class, () -> service.assertAccessible(repository, username));
        assertThrows(UnauthorizedException.class, () -> service.findById(10L, username));
        assertThrows(UnauthorizedException.class, () -> service.update(10L, request, username));
        assertThrows(UnauthorizedException.class, () -> service.delete(10L, username));
        verify(repositories, never()).save(any());
        verify(repositories, never()).findByActiveTrue();
        verify(repositories, never()).findByCreatedByIdAndActiveTrue(any());
        assertTrue(repository.isActive());
        assertEquals("original", repository.getName());
    }

    @Test
    void invalidAdministratorCannotAccessRepositories() {
        when(users.findByUsername("admin")).thenReturn(
                User.builder().username("admin").role("ADMIN").build());
        assertInvalidActorDenied("admin");
    }

    @Test
    void missingActorCannotAccessRepositories() {
        assertInvalidActorDenied("missing");
    }

    @Test
    void unknownRoleCannotAccessEvenOwnedRepository() {
        when(users.findByUsername("creator")).thenReturn(user(1L, "creator", "UNKNOWN"));
        assertInvalidActorDenied("creator");
    }

    @Test
    void blankActorCannotAccessRepositories() {
        assertInvalidActorDenied(" ");
    }

    @Test
    void deletedActorCannotAccessRepositories() {
        when(users.findByUsername("missing")).thenThrow(
                new com.prjudge.exception.ResourceNotFoundException("User not found"));
        assertInvalidActorDenied("missing");
    }
}
