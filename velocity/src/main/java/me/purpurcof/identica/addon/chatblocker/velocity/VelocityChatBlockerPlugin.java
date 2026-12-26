package me.purpurcof.identica.addon.chatblocker.velocity;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import dev.faststats.ErrorTracker;
import dev.faststats.FastStatsContext;
import dev.faststats.Metrics;
import dev.faststats.velocity.FastStatsVelocity;
import me.purpurcof.identica.addon.chatblocker.listener.PacketEventsListener;
import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.scheduler.ScheduledTask;
import lombok.Getter;
import me.purpurcof.identica.addon.chatblocker.collector.DefaultIdenticaMessageScanner;
import me.purpurcof.identica.addon.chatblocker.service.DefaultAuthenticationHoldService;
import me.purpurcof.identica.addon.chatblocker.service.DefaultMessageFilterService;
import me.whereareiam.identica.IdenticaAPI;
import org.slf4j.Logger;

import java.time.Duration;

@Plugin(
        id = "identica-chatblocker",
        name = "Identica-ChatBlocker",
        version = BuildConstants.VERSION,
        description = "Blocks chat messages during authentication",
        authors = {"purpurcof"},
        dependencies = {
                @Dependency(id = "identica"),
                @Dependency(id = "packetevents")
        }
)
public class VelocityChatBlockerPlugin {

    private static final Duration SCAN_RETRY_DELAY = Duration.ofSeconds(5);

    private final Logger logger;
    private final FastStatsVelocity fastStats;
    private final ProxyServer proxy;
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

    @Inject
    public VelocityChatBlockerPlugin(Logger logger, FastStatsVelocity fastStats, ProxyServer proxy) {
        this.logger = logger;
        this.fastStats = fastStats;
        this.proxy = proxy;
    }

    @Subscribe
    public void onProxyInitialize(ProxyInitializeEvent event) {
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
            FastStatsContext started = fastStats.builder()
                    .metrics(Metrics.Factory::create)
                    .errorTrackerService(tracker)
                    .build();
            context = started;
            errorTracker = tracker;
            started.ready();
        } catch (LinkageError | RuntimeException e) {
            logger.warn("Could not start FastStats; metrics and error tracking are disabled", e);
        }
    }

    @Subscribe
    public void onProxyShutdown(ProxyShutdownEvent event) {
        FastStatsContext current = context;
        ErrorTracker tracker = errorTracker;
        context = null;
        errorTracker = null;
        if (current != null) current.shutdown();
        // the tracker replaces the JVM's uncaught exception handler, so it has to be detached again
        if (tracker != null) tracker.detachErrorContext();

        logger.info("Identica-ChatBlocker shutting down");
        shutdown();
    }

    /**
     * Gives back what was registered, so nothing keeps calling into a plugin that is gone.
     */
    private void shutdown() {
        stopped = true;

        ScheduledTask pendingRetry = retryTask;
        retryTask = null;
        if (pendingRetry != null) pendingRetry.cancel();

        PacketListenerCommon registered = packetListener;
        packetListener = null;
        if (registered != null) {
            try {
                PacketEvents.getAPI().getEventManager().unregisterListener(registered);
            } catch (RuntimeException e) {
                logger.warn("Failed to unregister the packet listener", e);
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
                logger.warn("Failed to unregister the message scanner", e);
            }
        }
        if (holds != null) {
            try {
                api.getEventManager().unregister(holds);
            } catch (RuntimeException e) {
                logger.warn("Failed to unregister the authentication hold service", e);
            }
        }
    }

    private void initServices(IdenticaAPI identica) {
        // Identica can become ready after this plugin was told to stop
        if (stopped) return;

        this.identica = identica;
        DefaultAuthenticationHoldService heldConnections = new DefaultAuthenticationHoldService();
        this.heldConnections = heldConnections;
        identica.getEventManager().register(heldConnections);

        filterService = new DefaultMessageFilterService(identica.getPendingScenarioService(), heldConnections);

        messageScanner = new DefaultIdenticaMessageScanner(identica);
        messageScanner.scan();
        identica.getEventManager().register(messageScanner);

        logger.info("Identica-ChatBlocker initialized; message scanner ready: " + messageScanner.isReady());
        if (!messageScanner.isReady()) {
            logger.warn("Chat is NOT being filtered until Identica's messages are scanned; retrying once in "
                    + SCAN_RETRY_DELAY.toSeconds() + " seconds");
            retryTask = proxy.getScheduler().buildTask(this, this::retryScan).delay(SCAN_RETRY_DELAY).schedule();
        }
    }

    private void retryScan() {
        retryTask = null;
        if (stopped) return;

        DefaultIdenticaMessageScanner scanner = messageScanner;
        if (scanner == null || scanner.isReady()) return;

        scanner.scan();
        if (scanner.isReady()) {
            logger.info("Identica-ChatBlocker message scanner is ready after retry; chat filtering is active");
        } else {
            logger.warn("Identica-ChatBlocker message scanner is still not ready; chat is NOT being filtered until the next reload");
        }
    }
}
