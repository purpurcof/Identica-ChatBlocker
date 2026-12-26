package me.purpurcof.identica.addon.chatblocker.collector;

import me.whereareiam.identica.IdenticaAPI;
import me.whereareiam.identica.event.EventListener;
import me.whereareiam.identica.event.base.IdenticEvent;
import me.whereareiam.identica.event.lifecycle.IdenticaReloadedEvent;
import me.whereareiam.identica.model.config.MessageDocument;
import me.whereareiam.identica.model.config.Messages;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.CharBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Recognises Identica's own messages from the templates in its message documents.
 *
 * <p>A text is an Identica message when one of its lines <em>starts</em> with a template (after optional leading
 * whitespace). Matching at the start of a line, rather than anywhere in the text, is what keeps chat from other
 * players ("{@code <Mallory> Invalid verification code. ...}") from passing as an Identica message just because it
 * contains one of its sentences. A line is used rather than the whole text because Identica joins the lines of a
 * message body with newlines and several of them are blank or placeholders.</p>
 *
 * <p>{@code {prefix}} is replaced by the real prefix, so the text has to start with it as well. When the prefix
 * cannot be read it stays a bounded gap, like any other placeholder.</p>
 */
public class DefaultIdenticaMessageScanner implements IdenticaMessageScanner, EventListener {

    private final IdenticaAPI identica;
    private volatile Set<MessageTemplate> templates = Collections.emptySet();

    private static final Logger LOGGER = Logger.getLogger(DefaultIdenticaMessageScanner.class.getName());
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{[^}]+}");
    private static final Pattern LINE_BREAKS = Pattern.compile("\\R");
    private static final String PREFIX_PLACEHOLDER = "{prefix}";

    private static final int MAX_RECURSION_DEPTH = 8;
    private static final int MIN_LITERAL_LENGTH = 8;
    private static final int MAX_PLACEHOLDER_GAP = 64;
    // one template against one line: anchored matches need a few hundred steps, so this only ever stops pathological
    // templates, and it is reset for every template so such a template cannot hide the ones after it
    private static final long MAX_TEMPLATE_STEPS = 50_000L;
    // everything one message may cost, whatever the text is and how many templates and lines it has
    private static final long MAX_MESSAGE_STEPS = 2_000_000L;

    public DefaultIdenticaMessageScanner(IdenticaAPI identica) {
        this.identica = identica;
    }

    /**
     * {@code /identica admin reload} replaces the message documents, so the patterns are built again from the new ones.
     */
    @IdenticEvent
    @SuppressWarnings("unused")
    public void onReloaded(IdenticaReloadedEvent event) {
        scan();
    }

    @Override
    public void scan() {
        try {
            Collection<?> beans = loadMessageBeans();

            // sorted, so templates are tried in the same order on every start
            Set<String> rawStrings = new TreeSet<>();
            for (Object bean : beans) {
                collectStrings(bean, rawStrings);
            }

            String prefix = resolvePrefix(beans);

            Map<String, MessageTemplate> compiled = new LinkedHashMap<>();
            for (String raw : rawStrings) {
                if (raw == null || raw.isBlank()) continue;

                // every line is a template of its own, because a text is matched from the start of any of its lines.
                // A multi-line template is also kept whole, for lines that are too short to tell much on their own
                String plain = normalizeLineBreaks(MessageText.toPlain(raw));
                // the prefix is not a message: as a template of its own it would accept any line that starts with it
                if (prefix != null && plain.strip().equals(prefix.strip())) continue;
                List<String> candidates = new ArrayList<>(List.of(plain.split("\\R")));
                if (plain.indexOf('\n') >= 0) candidates.add(plain);

                for (String candidate : candidates) {
                    String cleaned = candidate.strip();
                    if (cleaned.length() < MIN_LITERAL_LENGTH) continue;

                    MessageTemplate template = compileTemplate(cleaned, prefix);
                    if (template != null) {
                        compiled.putIfAbsent(template.pattern().pattern(), template);
                    }
                }
            }

            this.templates = Collections.unmodifiableSet(new LinkedHashSet<>(compiled.values()));
            LOGGER.info("Identica message scanner: compiled " + compiled.size() + " patterns from " + rawStrings.size() + " raw strings"
                    + (prefix == null ? " (message prefix unknown, matching it loosely)" : ""));
        } catch (Exception e) {
            if (templates.isEmpty()) {
                LOGGER.log(Level.SEVERE, "Failed to scan Identica messages; chat is NOT being filtered", e);
            } else {
                LOGGER.log(Level.SEVERE, "Failed to scan Identica messages; keeping the previous " + templates.size()
                        + " templates, chat is still filtered with them", e);
            }
        }
    }

    @Override
    public boolean isReady() {
        return !templates.isEmpty();
    }

    @Override
    public boolean matchesAny(String plainText) {
        if (plainText == null || plainText.isEmpty()) return false;

        Set<MessageTemplate> current = templates;
        if (current.isEmpty()) return false;

        String text = normalizeLineBreaks(plainText);
        long total = 0;
        int length = text.length();
        int lineStart = 0;
        while (lineStart <= length) {
            int lineEnd = text.indexOf('\n', lineStart);
            if (lineEnd < 0) lineEnd = length;

            int from = lineStart;
            lineStart = lineEnd + 1;
            if (isBlank(text, from, lineEnd)) continue;

            // templates are matched from the first non-blank character of the line
            while (from < lineEnd && Character.isWhitespace(text.charAt(from))) from++;

            for (MessageTemplate template : current) {
                // the pattern can only match text that contains its literal after the line start, so a missing
                // literal saves the regex engine a pointless backtracking run
                if (!template.mightMatch(text, from)) continue;

                long allowed = Math.min(MAX_TEMPLATE_STEPS, MAX_MESSAGE_STEPS - total);
                if (allowed <= 0) {
                    LOGGER.log(Level.FINE, "Message matching exceeded its step budget; treating it as not an Identica message");
                    return false;
                }

                // the rest of the text from this line on, so templates that span lines can match too
                BoundedCharSequence bounded = new BoundedCharSequence(CharBuffer.wrap(text, from, length), allowed);
                try {
                    if (template.pattern().matcher(bounded).lookingAt()) return true;
                } catch (BoundedCharSequence.BudgetExceededException e) {
                    // a pathological template is skipped; the other templates still get their turn
                    LOGGER.log(Level.FINE, "Message template exceeded its step budget; trying the others");
                }

                total += bounded.steps();
            }
        }

        return false;
    }

    private static String normalizeLineBreaks(String text) {
        return LINE_BREAKS.matcher(text).replaceAll("\n");
    }

    private static boolean isBlank(String text, int from, int to) {
        for (int i = from; i < to; i++) {
            if (!Character.isWhitespace(text.charAt(i))) return false;
        }

        return true;
    }

    /**
     * Every messages document Identica has loaded: core's, the features' and those of each loaded provider. Each one
     * implements {@link MessageDocument}; other documents ({@code settings}, {@code commands}, ...) hold no
     * player-facing text and must not widen the set of allowed chat.
     */
    protected Collection<?> loadMessageBeans() {
        return identica.getConfigCatalog().documents(MessageDocument.class);
    }

    /**
     * The plain text of Identica's global message prefix, or {@code null} when it cannot be read.
     */
    protected String resolvePrefix(Collection<?> beans) {
        for (Object bean : beans) {
            if (!(bean instanceof Messages messages)) continue;

            String prefix = messages.getPrefix();

            String plain = MessageText.toPlain(prefix);
            return plain.isEmpty() ? null : plain;
        }

        return null;
    }

    private MessageTemplate compileTemplate(String template) {
        return compileTemplate(template, null);
    }

    /**
     * @param template a template as a player would see it, without formatting tags
     * @param prefix   the plain text {@code {prefix}} stands for, or {@code null} to treat it as a gap
     * @return a pattern that matches at the start of a line, or {@code null} when the template has too little
     * literal text of its own to tell Identica's messages from anything else
     */
    private MessageTemplate compileTemplate(String template, String prefix) {
        StringBuilder regex = new StringBuilder("\\s*");
        StringBuilder segment = new StringBuilder();
        int literalLength = 0;
        String anchor = "";
        int pendingGaps = 0;
        boolean literalSeen = false;

        Matcher matcher = PLACEHOLDER.matcher(template);
        int last = 0;
        while (matcher.find()) {
            String literal = template.substring(last, matcher.start());
            last = matcher.end();
            literalLength += literal.length();
            anchor = longest(anchor, literal.strip());
            segment.append(literal);

            if (prefix != null && matcher.group().equals(PREFIX_PLACEHOLDER)) {
                // the prefix is the same for every message, so it is made literal but is not counted as this
                // template's own text: it must not decide whether the template is specific enough, nor which
                // literal prefilters it. When it starts a line, matching begins at the first non-blank character,
                // so the prefix's own leading whitespace is covered by the pattern's leading optional whitespace.
                segment.append(matcher.start() == 0 ? prefix.stripLeading() : prefix);
                continue;
            }

            if (flush(regex, segment, pendingGaps)) {
                literalSeen = true;
                pendingGaps = 0;
            }
            pendingGaps++;
        }

        String tail = template.substring(last);
        literalLength += tail.length();
        anchor = longest(anchor, tail.strip());
        segment.append(tail);
        literalSeen |= flush(regex, segment, pendingGaps);

        if (!literalSeen || literalLength < MIN_LITERAL_LENGTH) return null;

        return new MessageTemplate(Pattern.compile(regex.toString(), Pattern.DOTALL), anchor);
    }

    /**
     * Appends the pending placeholder gap (if any) and the literal collected so far to the regular expression.
     * Adjacent placeholders arrive as one merged gap, because {@code .{0,64}?.{0,64}?} is {@code .{0,128}?} and only
     * the merged form keeps the engine from backtracking exponentially through the gaps.
     *
     * @return whether a literal was appended
     */
    private static boolean flush(StringBuilder regex, StringBuilder segment, int pendingGaps) {
        if (segment.isEmpty()) return false;

        if (pendingGaps > 0) {
            regex.append(".{0,").append((long) pendingGaps * MAX_PLACEHOLDER_GAP).append("}?");
        }

        regex.append(Pattern.quote(segment.toString()));
        segment.setLength(0);
        return true;
    }

    private static String longest(String current, String candidate) {
        return candidate.length() > current.length() ? candidate : current;
    }

    private void collectStrings(Object obj, Set<String> result) {
        collectStrings(obj, result, new IdentityHashMap<>(), 0);
    }

    private void collectStrings(Object obj, Set<String> result, Map<Object, Integer> visited, int depth) {
        if (obj == null) return;
        if (depth > MAX_RECURSION_DEPTH) return;
        Integer seenDepth = visited.get(obj);
        if (seenDepth != null && seenDepth <= depth) return;
        visited.put(obj, depth);

        try {
            switch (obj) {
                case String s -> {
                    result.add(s);
                    return;
                }

                case Collection<?> col -> {
                    for (Object item : col) {
                        collectStrings(item, result, visited, depth + 1);
                    }

                    return;
                }

                case Map<?, ?> map -> {
                    for (Object value : map.values()) {
                        collectStrings(value, result, visited, depth + 1);
                    }

                    return;
                }

                default -> {}
            }

            if (obj.getClass().isArray()) {
                int length = Array.getLength(obj);
                for (int i = 0; i < length; i++) {
                    collectStrings(Array.get(obj, i), result, visited, depth + 1);
                }

                return;
            }

            Class<?> clazz = obj.getClass();
            if (clazz.getName().startsWith("java.")) return;
            if (clazz.isEnum()) return;

            while (clazz != null && clazz != Object.class) {
                for (Field field : clazz.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) continue;

                    boolean accessible = field.canAccess(obj);
                    try {
                        if (!accessible) {
                            field.setAccessible(true);
                        }

                        Object value = field.get(obj);
                        collectStrings(value, result, visited, depth + 1);
                    } catch (SecurityException se) {
                        LOGGER.log(Level.WARNING, "Security manager denied access to field: " + field.getDeclaringClass().getName() + "." + field.getName(), se);
                    } catch (Exception e) {
                        LOGGER.log(Level.WARNING, "Exception ignored while accessing field: " + field.getDeclaringClass().getName() + "." + field.getName(), e);
                    } finally {
                        if (!accessible) {
                            try {
                                field.setAccessible(false);
                            } catch (Exception ignore) {}
                        }
                    }
                }

                clazz = clazz.getSuperclass();
            }
        } catch (Throwable t) {
            LOGGER.log(Level.WARNING, "Unexpected error during message collection", t);
        }
    }

    /**
     * One compiled template: the pattern a message is matched against from the start of a line, and its longest
     * literal part. A text that does not contain the literal after the line start cannot match the pattern, so the
     * regex engine stays away from almost every template.
     */
    public record MessageTemplate(@NotNull Pattern pattern, @NotNull String anchor) {

        boolean mightMatch(@NotNull String plainText, int from) {
            return anchor.isEmpty() || plainText.indexOf(anchor, from) >= 0;
        }
    }
}