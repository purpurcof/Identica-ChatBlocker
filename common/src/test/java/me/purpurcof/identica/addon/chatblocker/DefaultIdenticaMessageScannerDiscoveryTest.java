package me.purpurcof.identica.addon.chatblocker;

import me.purpurcof.identica.addon.chatblocker.collector.DefaultIdenticaMessageScanner;
import me.purpurcof.identica.addon.chatblocker.collector.IdenticaMessageScanner;
import me.whereareiam.identica.IdenticaAPI;
import me.whereareiam.identica.config.ConfigCatalog;
import me.whereareiam.identica.model.config.MessageDocument;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Default Identica Message Scanner: bean discovery and match budget")
class DefaultIdenticaMessageScannerDiscoveryTest {

    // shaped like Identica's messages documents (a class hierarchy with lists)
    @SuppressWarnings("unused") // read by the scanner through reflection
    static class BaseMessages implements MessageDocument {
        String expired = "<red>Your authentication window has expired.</red>";
    }

    @SuppressWarnings("unused") // read by the scanner through reflection
    static class CredentialMessages extends BaseMessages {
        List<String> prompt = List.of("<gray>Use <yellow>/pass</yellow> [Password] to continue.</gray>");
    }

    @SuppressWarnings("unused") // read by the scanner through reflection
    static class SharedPaths implements MessageDocument {
        List<Object> paths;

        SharedPaths(boolean deepFirst) {
            List<String> shared = List.of("<green>Please log in to proceed.</green>");
            Object deep = shared;
            for (int i = 0; i < 6; i++) deep = List.of(deep);
            paths = deepFirst ? List.of(deep, shared) : List.of(shared, deep);
        }
    }

    @SuppressWarnings("unused") // read by the scanner through reflection
    static class CyclicMessages implements MessageDocument {
        List<Object> messages = new ArrayList<>();

        CyclicMessages() {
            messages.add(messages);
            messages.add("<green>Please log in to proceed.</green>");
        }
    }

    @SuppressWarnings("unused") // read by the scanner through reflection
    static class TooDeepMessages implements MessageDocument {
        Object nested;

        TooDeepMessages() {
            Object nested = "<green>Please log in to proceed.</green>";
            for (int i = 0; i < 9; i++) nested = List.of(nested);
            this.nested = nested;
        }
    }

    private static IdenticaMessageScanner scannerWith(MessageDocument... documents) {
        ConfigCatalog catalog = mock(ConfigCatalog.class);
        when(catalog.documents(MessageDocument.class)).thenReturn(List.of(documents));
        IdenticaAPI identica = mock(IdenticaAPI.class);
        when(identica.getConfigCatalog()).thenReturn(catalog);

        return new DefaultIdenticaMessageScanner(identica);
    }

    @DisplayName("Is not ready before anything was scanned")
    @Test
    void notReadyBeforeScan() {
        assertFalse(scannerWith(new CredentialMessages()).isReady());
    }

    @DisplayName("Scans every messages document of the config catalog, including provider documents")
    @Test
    void scansAllBeans() {
        IdenticaMessageScanner scanner = scannerWith(new CredentialMessages());

        scanner.scan();

        assertTrue(scanner.isReady());
        assertTrue(scanner.matchesAny("Use /pass [Password] to continue."));
        assertTrue(scanner.matchesAny("Your authentication window has expired."));
        assertFalse(scanner.matchesAny("Steve joined the game"));
    }

    @DisplayName("Is not ready when the catalog holds no messages document")
    @Test
    void notReadyWithoutBeans() {
        IdenticaMessageScanner scanner = scannerWith();

        scanner.scan();

        assertFalse(scanner.isReady());
    }

    @DisplayName("A shared collection is found in either traversal order and not skipped after a deep visit")
    @Test
    void findsSharedCollectionsInEitherOrder() {
        for (boolean deepFirst : new boolean[]{true, false}) {
            IdenticaMessageScanner scanner = scannerWith(new SharedPaths(deepFirst));
            scanner.scan();

            assertTrue(scanner.isReady(), "deepFirst=" + deepFirst);
            assertTrue(scanner.matchesAny("Please log in to proceed."), "deepFirst=" + deepFirst);
        }
    }

    @DisplayName("A cyclic object graph is traversed without recursing forever")
    @Test
    void handlesCycles() {
        IdenticaMessageScanner scanner = scannerWith(new CyclicMessages());
        scanner.scan();

        assertTrue(scanner.isReady());
        assertTrue(scanner.matchesAny("Please log in to proceed."));
    }

    @DisplayName("The recursion limit still keeps strings nested too deeply out of the templates")
    @Test
    void keepsTheRecursionLimit() {
        IdenticaMessageScanner scanner = scannerWith(new TooDeepMessages());
        scanner.scan();

        assertFalse(scanner.isReady());
    }

    @DisplayName("A pathological template/message pair is cut off by the step budget instead of burning CPU")
    @Test
    void pathologicalMatchIsBounded() throws Exception {
        IdenticaMessageScanner scanner = scannerWith();
        // five placeholders compiled the way the scanner compiles them: {a} - {b} - {c} - {d} - {e} done
        String gap = ".{0,64}?";
        String regex = gap + Pattern.quote(" - ") + gap + Pattern.quote(" - ") + gap + Pattern.quote(" - ")
                + gap + Pattern.quote(" - ") + gap + Pattern.quote(" done");
        setTemplates(scanner, new DefaultIdenticaMessageScanner.MessageTemplate(Pattern.compile(regex, Pattern.DOTALL), ""));

        long start = System.nanoTime();
        boolean matched = scanner.matchesAny(" - ".repeat(80));
        long millis = (System.nanoTime() - start) / 1_000_000;

        assertFalse(matched);
        assertTrue(millis < 1500, "matching took " + millis + " ms");
    }

    @DisplayName("A pathological template does not hide a message another template matches")
    @Test
    void pathologicalTemplateDoesNotHideMatchingOne() throws Exception {
        IdenticaMessageScanner scanner = scannerWith();
        String gap = ".{0,64}?";
        String pathological = gap + Pattern.quote(" - ") + gap + Pattern.quote(" - ") + gap + Pattern.quote(" - ")
                + gap + Pattern.quote(" - ") + gap + Pattern.quote(" done");
        String prompt = "To create your password account, you have to";

        setTemplates(scanner,
                new DefaultIdenticaMessageScanner.MessageTemplate(Pattern.compile(pathological, Pattern.DOTALL), ""),
                new DefaultIdenticaMessageScanner.MessageTemplate(Pattern.compile(Pattern.quote(prompt), Pattern.DOTALL), prompt));

        long start = System.nanoTime();
        boolean matched = scanner.matchesAny(" - ".repeat(80) + "\n" + prompt);
        long millis = (System.nanoTime() - start) / 1_000_000;

        assertTrue(matched);
        assertTrue(millis < 1500, "matching took " + millis + " ms");
    }

    @DisplayName("Templates whose literal is absent are skipped, so they cannot exhaust the message budget")
    @Test
    void templatesWithAbsentLiteralsAreSkipped() throws Exception {
        IdenticaMessageScanner scanner = scannerWith();
        Pattern expensive = Pattern.compile(".{0,128}?" + Pattern.quote("selected for ") + ".{0,64}?" + Pattern.quote("."), Pattern.DOTALL);
        String prompt = "6-32 characters, at least 1 uppercase, 1 lowercase,";

        Set<DefaultIdenticaMessageScanner.MessageTemplate> templates = new LinkedHashSet<>();
        for (int i = 0; i < 200; i++) {
            templates.add(new DefaultIdenticaMessageScanner.MessageTemplate(expensive, "selected for"));
        }
        templates.add(new DefaultIdenticaMessageScanner.MessageTemplate(Pattern.compile(Pattern.quote(prompt), Pattern.DOTALL), prompt));

        Field field = DefaultIdenticaMessageScanner.class.getDeclaredField("templates");
        field.setAccessible(true);
        field.set(scanner, templates);

        long start = System.nanoTime();
        boolean matched = scanner.matchesAny(" \n Identica\n \n  " + prompt + "\n ");
        long millis = (System.nanoTime() - start) / 1_000_000;

        assertTrue(matched);
        assertTrue(millis < 500, "matching took " + millis + " ms");
    }

    private static void setTemplates(IdenticaMessageScanner scanner,
                                     DefaultIdenticaMessageScanner.MessageTemplate... templates) throws Exception {
        Field field = DefaultIdenticaMessageScanner.class.getDeclaredField("templates");
        field.setAccessible(true);
        field.set(scanner, new LinkedHashSet<>(List.of(templates)));
    }
}
