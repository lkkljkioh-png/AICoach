package com.aicoach.backend.repository;

import com.aicoach.backend.entity.UserEntity;
import org.springframework.data.repository.Repository;

import java.util.Optional;

public interface UserRepository extends Repository<UserEntity, Long> {

    // Deliberately omit bulk deletes, which bypass JPA lifecycle callbacks.
    UserEntity saveAndFlush(UserEntity user);

    Optional<UserEntity> findById(Long id);

    boolean existsByEmail(String email);

    Optional<UserEntity> findByEmail(String email);
}