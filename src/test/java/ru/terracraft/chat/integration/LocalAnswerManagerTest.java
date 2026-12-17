package ru.terracraft.chat.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.terracraft.chat.config.ChatConfig;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("LocalAnswerManager — локальные ответы без API")
class LocalAnswerManagerTest {

    @Test
    @DisplayName("&-коды и §-коды конвертируются в теги MiniMessage")
    void convertsLegacyCodes() {
        assertEquals("<gold>Привет <bold>мир <reset>!",
                LocalAnswerManager.convertLegacyCodes("&6Привет &lмир &r!"));
        assertEquals("<red>Ошибка <aqua>тут",
                LocalAnswerManager.convertLegacyCodes("§cОшибка §bтут"));
    }

    @Test
    @DisplayName("текст без кодов не меняется")
    void leavesPlainTextUntouched() {
        assertEquals("обычный текст 100% и & без кода",
                LocalAnswerManager.convertLegacyCodes("обычный текст 100% и & без кода"));
    }

    @Test
    @DisplayName("дефолтные регулярки ловят разные формулировки вопроса")
    void defaultPatternsSupportAlternatives() {
        ChatConfig cfg = de.exlll.configlib.YamlConfigurations.read(
                new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)),
                ChatConfig.class
        );

        assertEquals(15, cfg.localAnswers().playerCooldownSeconds());
        assertEquals(30, cfg.localAnswers().topicCooldownSeconds());
        assertEquals(20, cfg.localAnswers().responseDelayTicks());
        assertTrue(cfg.localAnswers().radiusOnly());

        assertTrue(cfg.localAnswers().answers().size() >= 15,
                "ожидается расширенный набор готовых ответов");

        assertTrue(matchesAny(cfg, "а где спавн?"), "должен найтись ответ про спавн");
        assertTrue(matchesAny(cfg, "как скрафтить наковальню"), "должен найтись ответ про наковальню");
        assertTrue(matchesAny(cfg, "где правила сервера?"), "должен найтись ответ про правила");
        assertTrue(matchesAny(cfg, "как телепортироваться домой"), "должен найтись ответ про телепорт");
        assertTrue(matchesAny(cfg, "как поставить портал в незер"), "должен найтись ответ про портал");
        assertTrue(matchesAny(cfg, "какие команды есть"), "должен найтись ответ про команды");
        assertTrue(matchesAny(cfg, "как зачаровать меч"), "должен найтись ответ про зачарования");
        assertTrue(matchesAny(cfg, "почему лагает на сервере"), "должен найтись ответ про лаги");
    }

    private static boolean matchesAny(ChatConfig cfg, String message) {
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        for (String regex : cfg.localAnswers().answers().keySet()) {
            Pattern p = Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
            if (p.matcher(lower).find()) return true;
        }
        return false;
    }
}
