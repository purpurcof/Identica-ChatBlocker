package me.purpurcof.identica.addon.chatblocker.listener;

import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChatMessage;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDisguisedChat;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSystemChatMessage;
import lombok.RequiredArgsConstructor;
import me.purpurcof.identica.addon.chatblocker.collector.IdenticaMessageScanner;
import me.purpurcof.identica.addon.chatblocker.service.MessageFilterService;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

@RequiredArgsConstructor
public class PacketEventsListener implements PacketListener {

    private static final Logger LOGGER = Logger.getLogger(PacketEventsListener.class.getName());

    private final Supplier<MessageFilterService> filterService;
    private final Supplier<IdenticaMessageScanner> messageScanner;

    @Override
    public void onPacketSend(@NotNull PacketSendEvent event) {
        if (!isChatPacket(event)) return;
        if (event.isCancelled()) return;

        MessageFilterService filter = filterService.get();
        IdenticaMessageScanner scanner = messageScanner.get();
        if (filter == null || scanner == null) return;

        User user = event.getUser();
        UUID playerUUID = user.getUUID();
        if (!filter.isBlocked(playerUUID)) return;

        String packetName = event.getPacketType().getName();
        boolean playerChat = isPlayerChat(packetName,
                user.getClientVersion().isNewerThanOrEquals(ClientVersion.V_1_19));

        // Player chat carries only the message content, so a player can type a line that looks like an Identica
        // prompt. It is dropped before any template is consulted: chat from players is never an Identica message.
        if (playerChat) {
            cancel(event, playerUUID);
            return;
        }

        String text = extractText(event);
        boolean ready = scanner.isReady();
        boolean matches = ready && text != null && scanner.matchesAny(text);

        // Identica's own messages must reach the player. Without templates its prompts cannot be told apart, and a
        // message that cannot be read is let through rather than risk hiding a prompt.
        if (shouldCancelSystemMessage(text, ready, matches)) cancel(event, playerUUID);
    }

    static boolean isPlayerChat(String packetName, boolean modernClient) {
        if (packetName.equals("DISGUISED_CHAT")) return true;
        return packetName.equals("CHAT_MESSAGE") && modernClient;
    }

    static boolean shouldCancelSystemMessage(String text, boolean scannerReady, boolean matchesTemplate) {
        // without any message templates Identica's own messages cannot be told apart, so filtering would hide them
        if (!scannerReady) return false;
        if (text == null) return false;

        return !matchesTemplate;
    }

    private static void cancel(PacketSendEvent event, UUID playerUUID) {
        // the text is deliberately not logged: it can be another player's private message
        LOGGER.log(Level.FINE, "Blocked {0} packet for {1}", new Object[]{event.getPacketType().getName(), playerUUID});
        event.setCancelled(true);
    }

    private boolean isChatPacket(PacketSendEvent event) {
        String name = event.getPacketType().getName();
        return name.equals("SYSTEM_CHAT_MESSAGE")
                || name.equals("CHAT_MESSAGE")
                || name.equals("DISGUISED_CHAT");
    }

    private String extractText(PacketSendEvent event) {
        try {
            String name = event.getPacketType().getName();
            switch (name) {
                case "SYSTEM_CHAT_MESSAGE" -> {
                    WrapperPlayServerSystemChatMessage wrapper = new WrapperPlayServerSystemChatMessage(event);
                    return PlainTextComponentSerializer.plainText().serialize(wrapper.getMessage());
                }

                case "CHAT_MESSAGE" -> {
                    WrapperPlayServerChatMessage wrapper = new WrapperPlayServerChatMessage(event);
                    return PlainTextComponentSerializer.plainText().serialize(wrapper.getMessage().getChatContent());
                }

                case "DISGUISED_CHAT" -> {
                    WrapperPlayServerDisguisedChat wrapper = new WrapperPlayServerDisguisedChat(event);
                    return PlainTextComponentSerializer.plainText().serialize(wrapper.getMessage());
                }
            }
        } catch (Exception e) {
            // Fail open on purpose: hiding a packet that could not be read could hide an Identica prompt. The log
            // makes that visible so an admin can see that the packet was delivered unchecked.
            LOGGER.log(Level.WARNING, "Failed to extract chat text; delivering the packet unread rather than risk hiding an Identica prompt", e);
        }

        return null;
    }
}