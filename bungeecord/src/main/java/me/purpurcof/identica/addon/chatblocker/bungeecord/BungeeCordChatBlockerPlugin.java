package me.purpurcof.identica.addon.chatblocker.bungeecord;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import dev.faststats.ErrorTracker;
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
import net.md_5.bungee.api.scheduler.ScheduledTask;

import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

public class BungeeCordChatBlockerPlugin extends Plugin {

    private static final long SCAN_RETRY_DELAY_SECONDS = 5L;

    @Getter
    private volatile DefaultMessageFilterService filterService;
    @Getter
    private volatile DefaultIdenticaMessageScanner messageScanner;

    private volatile FastStatsContext context;
    private volatile ErrorTracker errorTracker;
    private volatile PacketListenerCommon packetListener;
    private volatile IdenticaAPI identica;
    private volatile DefaultAuthenticationHoldService heldConnections;
    private volatile ScheduledTask retryTask;
    private volatile boolean stopped;

    @Override
    public void onEnable() {
        // a plugin reload enables this plugin again, in the same JVM
        stopped = false;

        packetListener = PacketEvents.getAPI().getEventManager().registerListener(
                new PacketEventsListener(this::getFilterService, this::getMessageScanner),
                PacketListenerPriority.NORMAL
        );

        IdenticaAPI.whenReady(this::initServices);

        startMetrics();
    }

    /**
     * Telemetry is optional: a failure to start it must not leave the blocker unregistered.
     */
    private void startMetrics() {
        try {
            ErrorTracker tracker = ErrorTracker.contextAware();
            FastStatsContext started = FastStatsBungee.builder(this)
                    .metrics(Metrics.Factory::create)
                    .errorTrackerService(tracker)
                    .build();
            context = started;
            errorTracker = tracker;
            started.ready();
        } catch (LinkageError | RuntimeException e) {
            getLogger().log(Level.WARNING, "Could not start FastStats; metrics and error tracking are disabled", e);
        }
    }

    @Override
    public void onDisable() {
        FastStatsContext current = context;
        ErrorTracker tracker = errorTracker;
        context = null;
        errorTracker = null;
        if (current != null) current.shutdown();
        // the tracker replaces the JVM's uncaught exception handler, so it has to be detached again
        if (tracker != null) tracker.detachErrorContext();

        getLogger().info("Identica-ChatBlocker shutting down");
        stopped = true;

        ScheduledTask pendingRetry = retryTask;
        retryTask = null;
        if (pendingRetry != null) pendingRetry.cancel();

        // Without this a plugin reload leaves the old listener running next to the new one
        PacketListenerCommon registered = packetListener;
        packetListener = null;
        if (registered != null) {
            try {
                PacketEvents.getAPI().getEventManager().unregisterListener(registered);
            } catch (RuntimeException e) {
                getLogger().warning("Failed to unregister the packet listener: " + e);
            }
        }

        DefaultIdenticaMessageScanner scanner = messageScanner;
        DefaultAuthenticationHoldService holds = heldConnections;
        IdenticaAPI api = identica;
        filterService = null;
        messageScanner = null;
        heldConnections = null;
        identica = null;
        if (api == null) return;

        if (scanner != null) {
            try {
                api.getEventManager().unregister(scanner);
            } catch (RuntimeException e) {
                getLogger().warning("Failed to unregister the message scanner: " + e);
            }
        }
        if (holds != null) {
            try {
                api.getEventManager().unregister(holds);
            } catch (RuntimeException e) {
                getLogger().warning("Failed to unregister the authentication hold service: " + e);
            }
        }
    }

    private void initServices(IdenticaAPI identica) {
        // Identica can become ready after this plugin was disabled
        if (stopped) return;

        this.identica = identica;
        DefaultAuthenticationHoldService heldConnections = new DefaultAuthenticationHoldService();
        this.heldConnections = heldConnections;
        identica.getEventManager().register(heldConnections);

        filterService = new DefaultMessageFilterService(identica.getPendingScenarioService(), heldConnections);

        messageScanner = new DefaultIdenticaMessageScanner(identica);
        messageScanner.scan();
        identica.getEventManager().register(messageScanner);

        getLogger().info("Identica-ChatBlocker initialized; message scanner ready: " + messageScanner.isReady());
        if (!messageScanner.isReady()) {
            getLogger().warning("Chat is NOT being filtered until Identica's messages are scanned; retrying once in "
                    + SCAN_RETRY_DELAY_SECONDS + " seconds");
            retryTask = getProxy().getScheduler().schedule(this, this::retryScan, SCAN_RETRY_DELAY_SECONDS, TimeUnit.SECONDS);
        }
    }

    private void retryScan() {
        retryTask = null;
        if (stopped) return;

        DefaultIdenticaMessageScanner scanner = messageScanner;
        if (scanner == null || scanner.isReady()) return;

        scanner.scan();
        if (scanner.isReady()) {
            getLogger().info("Identica-ChatBlocker message scanner is ready after retry; chat filtering is active");
        } else {
            getLogger().warning("Identica-ChatBlocker message scanner is still not ready; chat is NOT being filtered until the next reload");
        }
    }
}
