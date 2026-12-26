package me.purpurcof.identica.addon.chatblocker.collector;

import java.util.Locale;
import java.util.Set;

/**
 * Turns a MiniMessage template into the plain text a player sees, without needing MiniMessage itself (it is not
 * available to every platform this addon runs on).
 *
 * <p>Removing everything that matches {@code <[^>]+>} breaks on three shapes server owners use all the time: tags with
 * quoted arguments that contain tags ({@code <hover:show_text:'<red>x</red>'>}), argument text that merely looks like a
 * tag ({@code /login <password>}, which MiniMessage prints literally), and escaped brackets ({@code \<Enter>}). Here a
 * bracket group only counts as a tag when its name is a known MiniMessage tag, quoted arguments are respected, and
 * escapes are honoured.</p>
 */
final class MessageText {

    private static final Set<String> TAGS = Set.of(
            // colors
            "black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold", "gray", "grey",
            "dark_gray", "dark_grey", "blue", "green", "aqua", "red", "light_purple", "yellow", "white",
            "color", "colour", "c",
            // decorations
            "bold", "b", "italic", "i", "em", "underlined", "u", "strikethrough", "st", "obfuscated", "obf",
            // other formatting and interaction
            "reset", "click", "hover", "insert", "insertion", "font", "rainbow", "gradient", "transition",
            "pride", "shadow",
            // dynamic content: not reproducible from the template, but never visible as a literal tag
            "key", "lang", "tr", "translate", "lang_or", "tr_or", "translate_or", "selector", "sel", "score",
            "nbt", "data", "head", "sprite", "object", "atlas",
            // line breaks
            "newline", "br"
    );

    private MessageText() {}

    static String toPlain(String template) {
        int length = template.length();
        StringBuilder out = new StringBuilder(length);

        int i = 0;
        while (i < length) {
            char c = template.charAt(i);

            if (c == '\\' && i + 1 < length) {
                char next = template.charAt(i + 1);
                boolean escapesBracket = next == '<';
                boolean escapesBackslash = next == '\\' && i + 2 < length && template.charAt(i + 2) == '<';
                if (escapesBracket || escapesBackslash) {
                    out.append(next);
                    i += 2;
                    continue;
                }
            }

            if (c == '<') {
                int end = tagEnd(template, i);
                if (end > 0) {
                    String name = tagName(template, i + 1, end);
                    if (isKnownTag(name)) {
                        if (name.equals("newline") || name.equals("br")) out.append('\n');
                        i = end + 1;
                        continue;
                    }
                }
            }

            out.append(c);
            i++;
        }

        return out.toString();
    }

    /**
     * @return the index of the {@code >} closing the tag that opens at {@code start}, or {@code -1} when the
     * bracket does not open a well-formed tag
     */
    private static int tagEnd(String s, int start) {
        char quote = 0;
        for (int j = start + 1; j < s.length(); j++) {
            char ch = s.charAt(j);

            if (quote != 0) {
                if (ch == '\\' && j + 1 < s.length()) {
                    j++;
                } else if (ch == quote) {
                    quote = 0;
                }

                continue;
            }

            if ((ch == '\'' || ch == '"') && s.charAt(j - 1) == ':') {
                quote = ch;
            } else if (ch == '>') {
                return j;
            } else if (ch == '<') {
                return -1;
            }
        }

        return -1;
    }

    private static String tagName(String s, int from, int end) {
        int nameEnd = from;
        while (nameEnd < end && s.charAt(nameEnd) != ':') nameEnd++;

        String name = s.substring(from, nameEnd);
        if (name.startsWith("/") || name.startsWith("!")) name = name.substring(1);
        // a self-closing tag, <br/> and <newline/>, names the same tag as <br>
        if (name.endsWith("/")) name = name.substring(0, name.length() - 1);

        return name.toLowerCase(Locale.ROOT);
    }

    private static boolean isKnownTag(String name) {
        if (TAGS.contains(name)) return true;

        // <#rrggbb> and <#rrggbbaa>
        if (name.length() == 7 || name.length() == 9) {
            if (name.charAt(0) != '#') return false;
            for (int i = 1; i < name.length(); i++) {
                if (Character.digit(name.charAt(i), 16) < 0) return false;
            }

            return true;
        }

        return false;
    }
}