package net.ledok.duels_ld.tournament;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Reads and writes {@link TournamentSettings} fields by name, for {@code /duel tournament set <key> <value>} (and later
 * the Moderation form). Pure logic, unit tested.
 */
public final class SettingsEditor {
    private SettingsEditor() {
    }

    /** Every editable key with its current value, in declaration order. */
    public static Map<String, String> values(TournamentSettings settings) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Field f : fields()) {
            try {
                Object v = f.get(settings);
                out.put(f.getName(), v instanceof List<?> list ? String.join(",", list.stream().map(String::valueOf).toList())
                        : String.valueOf(v));
            } catch (IllegalAccessException ignored) {
            }
        }
        return out;
    }

    public static List<String> keys() {
        return fields().stream().map(Field::getName).toList();
    }

    /**
     * Sets one field. Returns null on success, else a short error code: {@code unknown_key} or {@code bad_value}.
     * Lists take comma-separated values ("" or "-" = empty). Enums ignore case.
     */
    public static String set(TournamentSettings settings, String key, String value) {
        Field field = null;
        for (Field f : fields()) {
            if (f.getName().equalsIgnoreCase(key)) {
                field = f;
                break;
            }
        }
        if (field == null) return "unknown_key";
        Class<?> type = field.getType();
        String v = value.trim();
        try {
            if (type == int.class) {
                field.setInt(settings, Integer.parseInt(v));
            } else if (type == double.class) {
                field.setDouble(settings, Double.parseDouble(v));
            } else if (type == boolean.class) {
                Boolean b = parseBoolean(v);
                if (b == null) return "bad_value";
                field.setBoolean(settings, b);
            } else if (type == String.class) {
                field.set(settings, v);
            } else if (type == List.class) {
                List<String> list = new ArrayList<>();
                if (!v.isEmpty() && !v.equals("-")) {
                    for (String part : v.split(",")) {
                        if (!part.isBlank()) list.add(part.trim());
                    }
                }
                field.set(settings, list);
            } else if (type.isEnum()) {
                Object match = null;
                for (Object constant : type.getEnumConstants()) {
                    if (((Enum<?>) constant).name().equalsIgnoreCase(v)) match = constant;
                }
                if (match == null) return "bad_value";
                field.set(settings, match);
            } else {
                return "unknown_key";
            }
        } catch (NumberFormatException | IllegalAccessException e) {
            return "bad_value";
        }
        return null;
    }

    /** The allowed words for an enum or boolean key (for suggestions), or an empty list. */
    public static List<String> choices(String key) {
        for (Field f : fields()) {
            if (!f.getName().equalsIgnoreCase(key)) continue;
            if (f.getType() == boolean.class) return List.of("true", "false");
            if (f.getType().isEnum()) {
                return Arrays.stream(f.getType().getEnumConstants())
                        .map(c -> ((Enum<?>) c).name().toLowerCase(Locale.ROOT)).toList();
            }
        }
        return List.of();
    }

    private static Boolean parseBoolean(String v) {
        return switch (v.toLowerCase(Locale.ROOT)) {
            case "true", "on", "yes", "1" -> true;
            case "false", "off", "no", "0" -> false;
            default -> null;
        };
    }

    private static List<Field> fields() {
        List<Field> out = new ArrayList<>();
        for (Field f : TournamentSettings.class.getDeclaredFields()) {
            int m = f.getModifiers();
            if (Modifier.isPublic(m) && !Modifier.isStatic(m) && !Modifier.isFinal(m)
                    && !TournamentSettings.ITEM_KEYS.contains(f.getName())) out.add(f); // item stacks aren't text
        }
        return out;
    }
}
