package me.purpurcof.identica.addon.chatblocker.service;

import lombok.RequiredArgsConstructor;
import me.whereareiam.identica.pipeline.PendingScenarioService;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Blocks a connection while Identica still waits for it to authenticate, register or migrate, and until the player has
 * been routed to the server they joined for.
 */
@RequiredArgsConstructor
public class DefaultMessageFilterService implements MessageFilterService {

    private final PendingScenarioService pendingScenarios;
    private final AuthenticationHoldService heldConnections;

    @Override
    public boolean isBlocked(@Nullable UUID connectionUniqueId) {
        // PacketEvents has no UUID for a connection that has not logged in yet; Identica follows none of those
        if (connectionUniqueId == null) return false;

        // Identica drops the pending scenario before routing the player to their server, so the
        // hold service keeps the connection blocked until the transfer is reached.
        return pendingScenarios.isPending(connectionUniqueId)
                || heldConnections.isHeld(connectionUniqueId);
    }
}
