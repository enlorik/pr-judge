package com.prjudge.repository;

import com.prjudge.domain.entity.Repository;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface RepositoryRepository extends JpaRepository<Repository, Long> {
    // Serialize ingestion even when the PR row does not exist yet.
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("select r from Repository r where r.id = :id")
    Optional<Repository> findByIdForIngestion(@org.springframework.data.repository.query.Param("id") Long id);

    List<Repository> findByCreatedByIdAndActiveTrue(Long userId);
    List<Repository> findByActiveTrue();
    Optional<Repository> findByOwnerAndNameAndActiveTrue(String owner, String name);
}
