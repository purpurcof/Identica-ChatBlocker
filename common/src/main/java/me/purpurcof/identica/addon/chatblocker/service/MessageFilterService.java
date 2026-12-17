package me.purpurcof.identica.addon.chatblocker.service;

import org.jetbrains.annotations.Nullable;

import java.util.UUID;

public interface MessageFilterService {

    boolean isBlocked(@Nullable UUID connectionUniqueId);
}
