package com.example.devsim.auth.infrastructure;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;

public interface AuthSessionRepository extends JpaRepository<AuthSessionEntity, String> {

    @Modifying
    @Query("delete from AuthSessionEntity s where s.expiresAt < :now")
    int deleteExpired(Instant now);
}
