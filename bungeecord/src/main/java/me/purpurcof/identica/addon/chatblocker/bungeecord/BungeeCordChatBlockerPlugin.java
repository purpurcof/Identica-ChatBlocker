package me.purpurcof.identica.addon.chatblocker.bungeecord;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import dev.faststats.FastStatsContext;
import dev.faststats.Metrics;
import dev.faststats.bungee.FastStatsBungee;
import me.purpurcof.identica.addon.chatblocker.collector.DefaultIdenticaMessageScanner;
import me.purpurcof.identica.addon.chatblocker.listener.PacketEventsListener;
import me.purpurcof.identica.addon.chatblocker.service.DefaultAuthenticationHoldService;
import me.purpurcof.identica.addon.chatblocker.service.DefaultMessageFilterService;
import me.whereareiam.identica.IdenticaAPI;
import lombok.Getter;
import net.md_5.bungee.api.plugin.Plugin;

public class BungeeCordChatBlockerPlugin extends Plugin {

    @Getter
    private volatile DefaultMessageFilterService filterService;
    @Getter
    private volatile DefaultIdenticaMessageScanner messageScanner;

    private volatile FastStatsContext context;

    @Override
    public void onEnable() {
        context = FastStatsBungee.builder(this)
                .metrics(Metrics.Factory::create)
                .build();
        context.ready();

        PacketEvents.getAPI().getEventManager().registerListener(
                new PacketEventsListener(this::getFilterService, this::getMessageScanner),
                PacketListenerPriority.NORMAL
        );

        IdenticaAPI.whenReady(this::initServices);
    }

    @Override
    public void onDisable() {
        FastStatsContext current = context;
        context = null;
        if (current != null) current.shutdown();

        getLogger().info("Identica-ChatBlocker shutting down");
    }

    private void initServices(IdenticaAPI identica) {
        DefaultAuthenticationHoldService heldConnections = new DefaultAuthenticationHoldService();
        identica.getEventManager().register(heldConnections);

        filterService = new DefaultMessageFilterService(identica.getPendingScenarioService(), heldConnections);

        messageScanner = new DefaultIdenticaMessageScanner(identica);
        messageScanner.scan();
        identica.getEventManager().register(messageScanner);

        getLogger().info("Identica-ChatBlocker initialized");
    }
}
