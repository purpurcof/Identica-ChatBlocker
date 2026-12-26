package me.purpurcof.identica.addon.chatblocker.collector;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

@DisplayName("MiniMessage to plain text")
class MessageTextTest {

    @DisplayName("Removes ordinary formatting tags")
    @Test
    void removesFormattingTags() {
        assertEquals("Hi there.", MessageText.toPlain("<white>Hi <red>there</red>.</white>"));
    }

    @DisplayName("Removes a tag whose quoted argument contains tags, argument included")
    @Test
    void removesNestedQuotedArguments() {
        assertEquals("Please log in.", MessageText.toPlain("<hover:show_text:'<red>Click to log in</red>'><green>Please log in.</green></hover>"));
    }

    @DisplayName("Keeps text that only looks like a tag")
    @Test
    void keepsUnknownTags() {
        assertEquals("Use /login <password> now.", MessageText.toPlain("<white>Use <yellow>/login <password></yellow> now.</white>"));
        assertEquals("if a < b and c > d", MessageText.toPlain("if a < b and c > d"));
        assertEquals("oops <red no end", MessageText.toPlain("oops <red no end"));
    }

    @DisplayName("Honours escaped brackets")
    @Test
    void honoursEscapes() {
        assertEquals("Press <Enter> to go", MessageText.toPlain("Press \\<Enter> to go"));
    }

    @DisplayName("Handles URLs and placeholders inside tag arguments")
    @Test
    void handlesClickArguments() {
        assertEquals("Open", MessageText.toPlain("<click:open_url:'https://x.io/?a=1&b={id}'>Open</click>"));
    }

    @DisplayName("Handles hex colors, negated decorations and line breaks")
    @Test
    void handlesHexNegationAndNewlines() {
        assertEquals("ab\nc", MessageText.toPlain("<#ff00aa>a<!italic>b<newline>c"));
    }

    @DisplayName("Treats self-closing line breaks as line breaks and keeps unknown self-closing tags")
    @Test
    void handlesSelfClosingLineBreaks() {
        assertEquals("a\nb", MessageText.toPlain("<white>a</white><br/><white>b</white>"));
        assertEquals("a\nb", MessageText.toPlain("<white>a</white><newline/><white>b</white>"));
        assertEquals("Use <foo/> now", MessageText.toPlain("Use <foo/> now"));
    }

    @DisplayName("Leaves placeholders alone")
    @Test
    void keepsPlaceholders() {
        assertEquals("{player} joined", MessageText.toPlain("<gray>{player} joined</gray>"));
    }
}
