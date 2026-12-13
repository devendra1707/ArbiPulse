package com.sharkdelta.scanner.repository;

import com.sharkdelta.scanner.entity.BotUserStateEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BotUserStateRepository extends JpaRepository<BotUserStateEntity, String> {
}
