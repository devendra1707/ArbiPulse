package com.sharkdelta.scanner.repository;

import com.sharkdelta.scanner.entity.BotUser;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface BotUserRepository extends JpaRepository<BotUser, Long> {
    Optional<BotUser> findByUsernameIgnoreCase(String username);
    Optional<BotUser> findByEmailIgnoreCase(String email);
    Optional<BotUser> findByMobileNumber(String mobileNumber);
    Optional<BotUser> findByUsernameIgnoreCaseOrEmailIgnoreCaseOrMobileNumber(
            String username, String email, String mobileNumber
    );
}
