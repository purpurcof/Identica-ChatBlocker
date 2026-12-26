package me.purpurcof.identica.addon.chatblocker;

import me.purpurcof.identica.addon.chatblocker.collector.DefaultIdenticaMessageScanner;
import me.whereareiam.identica.IdenticaAPI;
import me.whereareiam.identica.config.ConfigCatalog;
import me.whereareiam.identica.model.config.MessageDocument;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Default Identica Message Scanner: scan failures")
class DefaultIdenticaMessageScannerFailureTest {

    @SuppressWarnings("unused") // read by the scanner through reflection
    static class TestMessages implements MessageDocument {
        String prompt = "<red>Please log in to continue playing.</red>";
    }

    @DisplayName("Reports a severe failure when no templates were scanned and recovers on the next scan")
    @Test
    void reportsScanFailureAndRecoversOnNextScan() {
        ConfigCatalog catalog = mock(ConfigCatalog.class);
        when(catalog.documents(MessageDocument.class))
                .thenThrow(new IllegalStateException("catalog not ready"))
                .thenReturn(List.of(new TestMessages()))
                .thenThrow(new IllegalStateException("broken reload"));
        IdenticaAPI identica = mock(IdenticaAPI.class);
        when(identica.getConfigCatalog()).thenReturn(catalog);
        DefaultIdenticaMessageScanner scanner = new DefaultIdenticaMessageScanner(identica);

        Logger logger = Logger.getLogger(DefaultIdenticaMessageScanner.class.getName());
        List<LogRecord> records = new ArrayList<>();
        Handler handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.addHandler(handler);
        try {
            scanner.scan();

            assertFalse(scanner.isReady());
            assertTrue(records.stream().anyMatch(record -> record.getLevel() == Level.SEVERE
                    && record.getMessage().contains("chat is NOT being filtered")));

            records.clear();
            scanner.scan();

            assertTrue(scanner.isReady());
            assertTrue(scanner.matchesAny("Please log in to continue playing."));

            records.clear();
            scanner.scan();

            assertTrue(scanner.isReady());
            assertTrue(scanner.matchesAny("Please log in to continue playing."));
            assertTrue(records.stream().anyMatch(record -> record.getLevel() == Level.SEVERE
                    && record.getMessage().contains("keeping the previous")));
        } finally {
            logger.removeHandler(handler);
        }
    }
}
