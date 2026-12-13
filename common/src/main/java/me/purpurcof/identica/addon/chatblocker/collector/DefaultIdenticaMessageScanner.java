package me.purpurcof.identica.addon.chatblocker.collector;

import me.whereareiam.identica.IdenticaAPI;
import me.whereareiam.identica.event.EventListener;
import me.whereareiam.identica.event.base.IdenticEvent;
import me.whereareiam.identica.event.lifecycle.IdenticaReloadedEvent;
import me.whereareiam.identica.model.config.MessageDocument;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

public class DefaultIdenticaMessageScanner implements IdenticaMessageScanner, EventListener {

    private final IdenticaAPI identica;
    private volatile Set<MessageTemplate> templates = Collections.emptySet();

    private static final Logger LOGGER = Logger.getLogger(DefaultIdenticaMessageScanner.class.getName());
    private static final Pattern MINIMESSAGE_TAG = Pattern.compile("<[^>]+>");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{[^}]+}");

    private static final int MAX_RECURSION_DEPTH = 8;
    private static final int MIN_LITERAL_LENGTH = 8;
    private static final int MAX_PLACEHOLDER_GAP = 64;
    // far above what a legitimate template needs on a prompt (a few thousand steps), and small enough that
    // one pathological template cannot exhaust the message budget on its own
    private static final long MAX_TEMPLATE_STEPS = 250_000L;
    // the whole message stays bounded, whatever the text is and how many templates it has
    private static final long MAX_MESSAGE_STEPS = 2_000_000L;

    public DefaultIdenticaMessageScanner(IdenticaAPI identica) {
        this.identica = identica;
    }

    /**
     * {@code /identica admin reload} replaces the message documents, so the patterns are built again from the new ones.
     */
    @IdenticEvent
    public void onReloaded(IdenticaReloadedEvent event) {
        scan();
    }

    @Override
    public void scan() {
        try {
            Set<String> rawStrings = new HashSet<>();
            for (Object bean : loadMessageBeans()) {
                collectStrings(bean, rawStrings);
            }

            Set<MessageTemplate> compiled = new HashSet<>();
            for (String s : rawStrings) {
                if (s == null || s.isBlank()) continue;
                String cleaned = MINIMESSAGE_TAG.matcher(s).replaceAll("").strip();
                if (cleaned.length() < MIN_LITERAL_LENGTH) continue;

                MessageTemplate template = compileTemplate(cleaned);
                if (template != null) {
                    compiled.add(template);
                }
            }

            this.templates = Collections.unmodifiableSet(compiled);
            LOGGER.info("Identica message scanner: compiled " + compiled.size() + " patterns from " + rawStrings.size() + " raw strings");
        } catch (Exception e) {
            LOGGER.log(Level.WARNING, "Failed to scan Identica messages", e);
        }
    }

    @Override
    public boolean isReady() {
        return !templates.isEmpty();
    }

    @Override
    public boolean matchesAny(String plainText) {
        if (plainText == null || plainText.isEmpty()) return false;

        long remaining = MAX_MESSAGE_STEPS;
        for (MessageTemplate template : templates) {
            // the pattern can only match text that contains its literal, so a missing literal saves the regex
            // engine a pointless backtracking run
            if (!template.mightMatch(plainText)) continue;

            BoundedCharSequence bounded = new BoundedCharSequence(plainText, Math.min(MAX_TEMPLATE_STEPS, remaining));
            try {
                if (template.pattern().matcher(bounded).find()) return true;
            } catch (BoundedCharSequence.BudgetExceededException e) {
                // a pathological template is skipped; the other templates still get their turn
                LOGGER.log(Level.FINE, "Message template exceeded its step budget; trying the others");
            } finally {
                remaining -= Math.min(bounded.steps(), remaining);
            }

            if (remaining <= 0) {
                LOGGER.log(Level.FINE, "Message matching exceeded its step budget; treating it as not an Identica message");
                return false;
            }
        }

        return false;
    }

    /**
     * Every messages document Identica has loaded: core's, the features' and those of each loaded provider. Each one
     * implements {@link MessageDocument}; other documents ({@code settings}, {@code commands}, ...) hold no
     * player-facing text and must not widen the set of allowed chat.
     */
    protected Collection<?> loadMessageBeans() {
        return identica.getConfigCatalog().documents(MessageDocument.class);
    }

    private MessageTemplate compileTemplate(String template) {
        String[] parts = PLACEHOLDER.split(template, -1);
        int totalLiteralLength = 0;
        for (String part : parts) {
            totalLiteralLength += part.length();
        }

        if (totalLiteralLength < MIN_LITERAL_LENGTH) return null;

        StringBuilder regex = new StringBuilder();
        String anchor = "";
        boolean literalSeen = false;
        int pendingGaps = 0;
        for (int i = 0; i < parts.length; i++) {
            // every part boundary is a placeholder; adjacent placeholders are merged into one wildcard because
            // .{0,64}?.{0,64}? is .{0,128}?, and only the merged form keeps the engine from backtracking
            // exponentially through the gaps
            if (i > 0) pendingGaps++;

            String part = parts[i];
            if (part.isEmpty()) continue;

            if (pendingGaps > 0) {
                regex.append(".{0,").append((long) pendingGaps * MAX_PLACEHOLDER_GAP).append("}?");
            }

            regex.append(Pattern.quote(part));
            String literal = part.strip();
            if (literal.length() > anchor.length()) {
                anchor = literal;
            }

            literalSeen = true;
            pendingGaps = 0;
        }

        if (!literalSeen) return null;
        if (pendingGaps > 0) {
            regex.append(".{0,").append((long) pendingGaps * MAX_PLACEHOLDER_GAP).append("}?");
        }

        return new MessageTemplate(Pattern.compile(regex.toString(), Pattern.DOTALL), anchor);
    }

    private void collectStrings(Object obj, Set<String> result) {
        collectStrings(obj, result, new IdentityHashMap<>(), 0);
    }

    private void collectStrings(Object obj, Set<String> result, Map<Object, Boolean> visited, int depth) {
        if (obj == null) return;
        if (depth > MAX_RECURSION_DEPTH) return;
        if (visited.containsKey(obj)) return;
        visited.put(obj, Boolean.TRUE);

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
     * One compiled template: the pattern a message is matched against, and its longest literal part. A message that
     * does not contain the literal cannot match the pattern, so the regex engine stays away from almost every
     * template.
     */
    public record MessageTemplate(@NotNull Pattern pattern, @NotNull String anchor) {

        boolean mightMatch(@NotNull String plainText) {
            return anchor.isEmpty() || plainText.contains(anchor);
        }
    }
}