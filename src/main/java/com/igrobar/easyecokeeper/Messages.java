package com.igrobar.easyecokeeper;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Тексты плагина на выбранном языке (config.yml: language).
 * Plugin texts in the selected language (config.yml: language).
 *
 * Тексты по умолчанию лежат в jar (lang/en.yml, lang/ru.yml), копии — в plugins/EasyEcoKeeper/lang/,
 * их можно править. Ключ, которого нет в файле на диске, берётся из jar.
 */
final class Messages {
    static final List<String> LANGUAGES = List.of("en", "ru");
    static final String DEFAULT_LANGUAGE = "en";

    private final String language;
    private final Map<String, String> texts;

    Messages(String language, Map<String, String> texts) {
        this.language = language;
        this.texts = texts;
    }

    String language() {
        return this.language;
    }

    /** Текст по ключу с подстановкой пар "%name%", значение. */
    String get(String key, Object... placeholders) {
        String text = this.texts.getOrDefault(key, key);
        for (int i = 0; i + 1 < placeholders.length; i += 2) {
            text = text.replace(String.valueOf(placeholders[i]), String.valueOf(placeholders[i + 1]));
        }
        return text;
    }

    Map<String, String> texts() {
        return this.texts;
    }

    /** ru, ru_RU, russian → ru; en, en_US → en; null — неизвестный язык. */
    static String normalize(String value) {
        if (value == null || value.isBlank()) {
            return DEFAULT_LANGUAGE;
        }
        String lower = value.trim().toLowerCase(Locale.ROOT);
        if (lower.startsWith("ru") || lower.startsWith("рус")) {
            return "ru";
        }
        if (lower.startsWith("en")) {
            return "en";
        }
        return null;
    }

    /** Загружает тексты для языка из config.yml и копирует файлы языков в папку плагина, если их там нет. */
    static Messages load(EasyEcoKeeper plugin, String configured) {
        String language = normalize(configured);
        if (language == null) {
            plugin.getLogger().warning("Unknown language '" + configured + "' in config.yml, using en. "
                    + "/ Неизвестный язык '" + configured + "' в config.yml, используется en.");
            language = DEFAULT_LANGUAGE;
        }
        for (String code : LANGUAGES) {
            File file = new File(plugin.getDataFolder(), "lang/" + code + ".yml");
            if (!file.exists()) {
                try {
                    plugin.saveResource("lang/" + code + ".yml", false);
                } catch (RuntimeException exception) {
                    plugin.getLogger().warning("Could not create lang/" + code + ".yml: " + exception.getMessage());
                }
            }
        }
        Map<String, String> texts = defaults(language);
        File file = new File(plugin.getDataFolder(), "lang/" + language + ".yml");
        if (file.isFile()) {
            YamlConfiguration custom = YamlConfiguration.loadConfiguration(file);
            for (String key : texts.keySet()) {
                if (custom.isString(key)) {
                    texts.put(key, custom.getString(key));
                }
            }
        }
        return new Messages(language, texts);
    }

    /** Тексты по умолчанию из jar. */
    static Map<String, String> defaults(String language) {
        String code = LANGUAGES.contains(language) ? language : DEFAULT_LANGUAGE;
        try (InputStream stream = Messages.class.getResourceAsStream("/lang/" + code + ".yml")) {
            if (stream == null) {
                return new LinkedHashMap<>();
            }
            return parse(new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8)));
        } catch (IOException exception) {
            return new LinkedHashMap<>();
        }
    }

    /**
     * Читает плоский YAML вида key: "value" (так устроены файлы языков в jar).
     * Файлы на диске читает YamlConfiguration, этот разбор нужен только для текстов по умолчанию.
     */
    static Map<String, String> parse(BufferedReader reader) throws IOException {
        Map<String, String> result = new LinkedHashMap<>();
        String line;
        while ((line = reader.readLine()) != null) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            int colon = trimmed.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String key = trimmed.substring(0, colon).trim();
            String value = trimmed.substring(colon + 1).trim();
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\");
            } else if (value.length() >= 2 && value.startsWith("'") && value.endsWith("'")) {
                value = value.substring(1, value.length() - 1).replace("''", "'");
            }
            result.put(key, value);
        }
        return result;
    }

    static Messages fallback() {
        return new Messages(DEFAULT_LANGUAGE, defaults(DEFAULT_LANGUAGE));
    }
}
