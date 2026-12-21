package com.logapriya.redirectx.link;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

public interface LinkRepository extends JpaRepository<Link, Long>, JpaSpecificationExecutor<Link> {

    Optional<Link> findByShortCode(String shortCode);

    Optional<Link> findByIdAndOwnerId(Long id, Long ownerId);
}
