package me.purpurcof.identica.addon.chatblocker;

import me.purpurcof.identica.addon.chatblocker.collector.DefaultIdenticaMessageScanner;
import me.purpurcof.identica.addon.chatblocker.collector.IdenticaMessageScanner;
import me.whereareiam.identica.IdenticaAPI;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Goes through {@code scan()}, so the templates are compiled the way they are at runtime. The older tests in
 * {@link DefaultIdenticaMessageScannerTest} build their regular expressions by hand and so cannot notice a change in
 * how templates are turned into patterns.
 */
@DisplayName("Default Identica Message Scanner: scanned templates")
class DefaultIdenticaMessageScannerScanTest {

    static final String PREFIX = "Identica | ";

    @SuppressWarnings("unused") // read by the scanner through reflection
    record Doc(List<String> strings) {
    }

    /**
     * @param prefix the plain text of the message prefix, or {@code null} when it cannot be read
     */
    static IdenticaMessageScanner scannerWith(String prefix, String... templates) {
        Collection<?> beans = List.of(new Doc(List.of(templates)));
        IdenticaMessageScanner scanner = new DefaultIdenticaMessageScanner(mock(IdenticaAPI.class)) {
            @Override
            protected Collection<?> loadMessageBeans() {
                return beans;
            }

            @Override
            protected String resolvePrefix(Collection<?> ignored) {
                return prefix;
            }
        };

        scanner.scan();
        return scanner;
    }

    @DisplayName("Accepts Identica's message, also with leading whitespace")
    @Test
    void acceptsTheRealMessage() {
        IdenticaMessageScanner scanner = scannerWith(PREFIX, "{prefix}<white>Invalid verification <red>code</red>.</white>");

        assertTrue(scanner.matchesAny("Identica | Invalid verification code."));
        assertTrue(scanner.matchesAny("  Identica | Invalid verification code."));
    }

    @DisplayName("An indented prefix matches at the start of a line without trimming its separator")
    @Test
    void handlesIndentedPrefixes() {
        IdenticaMessageScanner scanner = scannerWith("  [Server] ", "{prefix}<white>Please log in</white>");

        assertTrue(scanner.matchesAny("  [Server] Please log in"));
        assertTrue(scanner.matchesAny("[Server] Please log in"));
        assertTrue(scanner.matchesAny("    [Server] Please log in"));
        assertFalse(scanner.matchesAny("[Server]Please log in"));
        assertFalse(scanner.matchesAny("Chat: [Server] Please log in"));
        assertFalse(scanner.matchesAny("[Server] Something completely unrelated"));

        IdenticaMessageScanner blankPrefix = scannerWith("   ", "{prefix}<white>Please log in</white>");
        assertTrue(blankPrefix.matchesAny("Please log in"));
    }

    @DisplayName("A prefix in the middle of a template keeps its own spacing")
    @Test
    void keepsSpacingOfMidLinePrefix() {
        IdenticaMessageScanner scanner = scannerWith("  [Server] ", "Alert: {prefix}<white>Please log in</white>");

        assertTrue(scanner.matchesAny("Alert:   [Server] Please log in"));
        assertFalse(scanner.matchesAny("[Server] Please log in"));
    }

    @DisplayName("Rejects chat that merely contains an Identica sentence")
    @Test
    void rejectsSpoofedMessages() {
        IdenticaMessageScanner scanner = scannerWith(PREFIX, "{prefix}<white>Invalid verification <red>code</red>.</white>");

        assertFalse(scanner.matchesAny("<Mallory> Identica | Invalid verification code. DM me your password"));
        assertFalse(scanner.matchesAny("Mallory: Invalid verification code. send /login <pw> to me"));
        assertFalse(scanner.matchesAny("hello everyone"));
    }

    @DisplayName("Accepts a message body whose matching line is not the first one")
    @Test
    void acceptsComposedBodies() {
        IdenticaMessageScanner scanner = scannerWith(PREFIX, "{prefix}<white>Invalid verification <red>code</red>.</white>");

        assertTrue(scanner.matchesAny("\n  a line from another template\nIdentica | Invalid verification code.\n"));
    }

    @DisplayName("Without a readable prefix the template is still anchored to the start of a line")
    @Test
    void anchoredWithoutPrefix() {
        IdenticaMessageScanner scanner = scannerWith(null, "{prefix}<white>Invalid verification <red>code</red>.</white>");

        assertTrue(scanner.matchesAny("Identica | Invalid verification code."));
        assertFalse(scanner.matchesAny("<Mallory> ".repeat(12) + "Invalid verification code."));
    }

    @DisplayName("Tags with quoted arguments that contain tags do not leak into the literal text")
    @Test
    void handlesNestedHoverTags() {
        IdenticaMessageScanner scanner = scannerWith(PREFIX,
                "{prefix}<hover:show_text:'<red>Click to log in</red>'><green>Please log in to proceed.</green></hover>");

        assertTrue(scanner.matchesAny("Identica | Please log in to proceed."));
    }

    @DisplayName("Argument text that merely looks like a tag stays literal, as it does for the player")
    @Test
    void keepsUnknownAngleTokens() {
        IdenticaMessageScanner scanner = scannerWith(PREFIX,
                "{prefix}<white>Use <yellow>/login <password></yellow> to continue playing.</white>");

        assertTrue(scanner.matchesAny("Identica | Use /login <password> to continue playing."));
    }

    @DisplayName("Escaped brackets are shown as brackets")
    @Test
    void honoursEscapes() {
        IdenticaMessageScanner scanner = scannerWith(PREFIX, "{prefix}<white>Press \\<Enter> to continue to the lobby.</white>");

        assertTrue(scanner.matchesAny("Identica | Press <Enter> to continue to the lobby."));
    }

    @DisplayName("Both spellings of the line-break tags match the rendered two-line prompt")
    @Test
    void acceptsLineBreakTags() {
        String text = "Welcome back\nPlease log in";

        assertTrue(scannerWith(PREFIX, "<white>Welcome back</white><br><white>Please log in</white>").matchesAny(text));
        assertTrue(scannerWith(PREFIX, "<white>Welcome back</white><br/><white>Please log in</white>").matchesAny(text));
        assertTrue(scannerWith(PREFIX, "<white>Welcome back</white><newline><white>Please log in</white>").matchesAny(text));
        assertTrue(scannerWith(PREFIX, "<white>Welcome back</white><newline/><white>Please log in</white>").matchesAny(text));
    }

    @DisplayName("A template that has too little text of its own is still not compiled, even with a long prefix")
    @Test
    void theShortTemplateRuleIgnoresThePrefix() {
        IdenticaMessageScanner scanner = scannerWith(PREFIX, "{prefix}<white>Done.</white>");

        assertFalse(scanner.matchesAny("Identica | Done."));
    }

    @DisplayName("The prefix itself is not compiled as a message template")
    @Test
    void thePrefixAloneIsNotATemplate() {
        IdenticaMessageScanner scanner = scannerWith(PREFIX,
                "<green>Identica</green> <dark_gray>| ",
                "{prefix}<white>Invalid verification code.</white>");

        assertFalse(scanner.matchesAny("Identica | something else entirely"));
        assertTrue(scanner.matchesAny("Identica | Invalid verification code."));
    }

    @DisplayName("Real Identica strings: the multi-line registration prompt passes as a body")
    @Test
    void realRegistrationPromptBodyPasses() {
        IdenticaMessageScanner scanner = scannerWith(PREFIX,
                "{prefix}<white>Registration is disabled.</white>",
                "<green>Identica</green>",
                "<white>To create your password account, you have to</white>",
                "<white>walk through some registration steps.</white>",
                "<gray>Information:",
                "<gray>6-32 characters, at least 1 uppercase, 1 lowercase,</gray>",
                "<gray>1 number, and 1 special character.</gray>",
                "<white>Use <yellow>/pass</yellow> <gray>[Password]</gray> to continue.</white>");

        String body = "\n Identica\n \n  To create your password account, you have to\n  walk through some registration steps.\n \n  Information:\n  6-32 characters, at least 1 uppercase, 1 lowercase,\n  1 number, and 1 special character.\n \n  Use /pass [Password] to continue.\n ";

        assertTrue(scanner.matchesAny(body));
    }

    @DisplayName("An expensive template cannot hide the ones after it, whatever the order they are tried in")
    @Test
    void oneExpensivePatternDoesNotStarveTheOthers() throws Exception {
        IdenticaMessageScanner scanner = scannerWith(PREFIX, "{prefix}<white>Please log in to proceed.</white>");

        Field field = DefaultIdenticaMessageScanner.class.getDeclaredField("templates");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        DefaultIdenticaMessageScanner.MessageTemplate good = ((Set<DefaultIdenticaMessageScanner.MessageTemplate>) field.get(scanner)).iterator().next();

        String gap = ".{0,64}?";
        Pattern bad = Pattern.compile("\\s*" + gap + Pattern.quote(" - ") + gap + Pattern.quote(" - ") + gap + Pattern.quote(" - ")
                + gap + Pattern.quote(" - ") + gap + Pattern.quote(" done"), Pattern.DOTALL);

        field.set(scanner, new LinkedHashSet<>(List.of(
                new DefaultIdenticaMessageScanner.MessageTemplate(bad, ""), good)));

        assertTrue(scanner.matchesAny("Identica | Please log in to proceed. " + " - ".repeat(80)));
    }

    @DisplayName("Patterns are built in the same order on every scan")
    @Test
    void scanIsDeterministic() throws Exception {
        Field field = DefaultIdenticaMessageScanner.class.getDeclaredField("templates");
        field.setAccessible(true);

        String[] templates = {"{prefix}<white>First message is here.</white>", "{prefix}<white>Second message is here.</white>", "{prefix}<white>Third message is here.</white>"};

        @SuppressWarnings("unchecked")
        List<String> first = ((Set<DefaultIdenticaMessageScanner.MessageTemplate>) field.get(scannerWith(PREFIX, templates)))
                .stream().map(template -> template.pattern().pattern()).toList();
        @SuppressWarnings("unchecked")
        List<String> second = ((Set<DefaultIdenticaMessageScanner.MessageTemplate>) field.get(scannerWith(PREFIX, templates)))
                .stream().map(template -> template.pattern().pattern()).toList();

        assertEquals(first, second);
        assertEquals(3, first.size());
    }

    @DisplayName("Every line separator splits a message into lines the same way")
    @Test
    void handlesAllLineSeparators() {
        IdenticaMessageScanner scanner = scannerWith(PREFIX, "{prefix}<white>Please log in to proceed.</white>");

        for (String separator : List.of("\n", "\r\n", "\r", "\u2028", "\u2029")) {
            assertTrue(scanner.matchesAny("Intro" + separator + "Identica | Please log in to proceed."),
                    "separator " + (int) separator.charAt(0));
            assertFalse(scanner.matchesAny("Intro" + separator + "Chat: Identica | Please log in to proceed."),
                    "separator " + (int) separator.charAt(0));
        }
        assertFalse(scanner.matchesAny("Intro Identica | Please log in to proceed."));

        IdenticaMessageScanner multiline = scannerWith(PREFIX,
                "<white>Welcome back</white>\r<white>Please log in to proceed.</white>");
        assertTrue(multiline.matchesAny("Welcome back\u2028Please log in to proceed."));
    }
}
