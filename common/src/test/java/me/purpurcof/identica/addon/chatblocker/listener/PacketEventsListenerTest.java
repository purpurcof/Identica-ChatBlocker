package me.purpurcof.identica.addon.chatblocker.listener;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import me.purpurcof.identica.addon.chatblocker.collector.IdenticaMessageScanner;
import me.purpurcof.identica.addon.chatblocker.service.MessageFilterService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Packet Events Chat Listener")
class PacketEventsListenerTest {

    private static final String PROMPT = "Identica | Invalid verification code.";

    private final MessageFilterService filter = mock(MessageFilterService.class);
    private final IdenticaMessageScanner scanner = mock(IdenticaMessageScanner.class);
    private final PacketEventsListener listener = new PacketEventsListener(() -> filter, () -> scanner);
    private final UUID playerId = UUID.randomUUID();

    private PacketSendEvent event(String packetName, ClientVersion version) {
        User user = mock(User.class);
        when(user.getUUID()).thenReturn(playerId);
        when(user.getClientVersion()).thenReturn(version);

        PacketTypeCommon type = mock(PacketTypeCommon.class);
        when(type.getName()).thenReturn(packetName);

        PacketSendEvent event = mock(PacketSendEvent.class);
        when(event.getPacketType()).thenReturn(type);
        when(event.getUser()).thenReturn(user);
        when(event.isCancelled()).thenReturn(false);
        return event;
    }

    @DisplayName("Drops disguised player chat even when its content matches an Identica template")
    @Test
    void dropsDisguisedChatMatchingTemplate() {
        when(filter.isBlocked(playerId)).thenReturn(true);
        when(scanner.isReady()).thenReturn(true);
        when(scanner.matchesAny(anyString())).thenReturn(true);
        PacketSendEvent event = event("DISGUISED_CHAT", ClientVersion.V_1_20_5);

        listener.onPacketSend(event);

        verify(event).setCancelled(true);
        verify(scanner, never()).matchesAny(anyString());
    }

    @DisplayName("Drops 1.19+ player chat even when its content matches an Identica template")
    @Test
    void dropsModernChatMessageMatchingTemplate() {
        when(filter.isBlocked(playerId)).thenReturn(true);
        when(scanner.isReady()).thenReturn(true);
        when(scanner.matchesAny(anyString())).thenReturn(true);
        PacketSendEvent event = event("CHAT_MESSAGE", ClientVersion.V_1_19);

        listener.onPacketSend(event);

        verify(event).setCancelled(true);
        verify(scanner, never()).matchesAny(anyString());
    }

    @DisplayName("Leaves chat of players that are not blocked alone")
    @Test
    void ignoresUnblockedPlayers() {
        when(filter.isBlocked(playerId)).thenReturn(false);
        PacketSendEvent event = event("DISGUISED_CHAT", ClientVersion.V_1_20_5);

        listener.onPacketSend(event);

        verify(event, never()).setCancelled(anyBoolean());
    }

    @DisplayName("Recognises player chat packets by packet type and client version")
    @Test
    void recognisesPlayerChatPackets() {
        assertTrue(PacketEventsListener.isPlayerChat("DISGUISED_CHAT", false));
        assertTrue(PacketEventsListener.isPlayerChat("CHAT_MESSAGE", true));
        assertFalse(PacketEventsListener.isPlayerChat("CHAT_MESSAGE", false));
        assertFalse(PacketEventsListener.isPlayerChat("SYSTEM_CHAT_MESSAGE", true));
    }

    @DisplayName("Filters system chat only when templates are ready and the message does not match one")
    @Test
    void decidesSystemChat() {
        assertFalse(PacketEventsListener.shouldCancelSystemMessage(PROMPT, true, true));
        assertTrue(PacketEventsListener.shouldCancelSystemMessage("Hello", true, false));
        assertFalse(PacketEventsListener.shouldCancelSystemMessage("Hello", false, false));
        assertFalse(PacketEventsListener.shouldCancelSystemMessage(null, true, false));
    }
}
