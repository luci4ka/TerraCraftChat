package ru.terracraft.chat.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.terracraft.chat.moderation.ChatModerator;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("modules — переключатели модулей в конфиге")
class ModulesConfigTest {

    private static ChatConfig config(String yaml) {
        return de.exlll.configlib.YamlConfigurations.read(
                new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)),
                ChatConfig.class
        );
    }

    @Test
    @DisplayName("по умолчанию все модули включены")
    void allModulesEnabledByDefault() {
        var m = config("{}").modules();
        assertTrue(m.chat());
        assertTrue(m.channels());
        assertTrue(m.threads());
        assertTrue(m.mentions());
        assertTrue(m.moderation());
        assertTrue(m.rp());
        assertTrue(m.socialSpy());
        assertTrue(m.delete());
        assertTrue(m.logging());
        assertTrue(m.discord());
        assertTrue(m.autobroadcast());
        assertTrue(m.emoji());
        assertTrue(m.localAnswers());
        assertTrue(m.chatGames());
        assertTrue(m.groups());
        assertTrue(m.privateMessages());
        assertTrue(m.ignore());
        assertTrue(m.nicks());
        assertTrue(m.history());
        assertTrue(m.display());
        assertTrue(m.placeholders());
        assertTrue(m.updateChecker());
        assertTrue(m.storage());
    }

    @Test
    @DisplayName("модуль можно выключить, остальные остаются включёнными")
    void singleModuleCanBeDisabled() {
        var m = config("""
                modules:
                  chatGames: false
                  discord: false
                """).modules();

        assertFalse(m.chatGames());
        assertFalse(m.discord());
        assertTrue(m.chat());
        assertTrue(m.channels());
        assertTrue(m.moderation());
    }

    @Test
    @DisplayName("выключенный модуль moderation отключает фильтр мата и кулдаун")
    void disabledModerationSkipsChecks() {
        ChatConfig cfg = config("""
                modules:
                  moderation: false
                moderation:
                  cooldown: 5
                  swearFilterEnabled: true
                  swearWords: ["сука"]
                """);

        ChatModerator moderator = new ChatModerator(cfg);
        UUID player = UUID.randomUUID();
        ChatModerator.Bypass noBypass =
                new ChatModerator.Bypass(false, false, false, false, false, false, false);

        var first = moderator.checkAndRecord(player, "ты сука", noBypass, 0);
        var second = moderator.checkAndRecord(player, "ты сука", noBypass, 0);

        assertEquals("ты сука",
                assertInstanceOf(ChatModerator.Outcome.Allowed.class, first).message());
        assertEquals("ты сука",
                assertInstanceOf(ChatModerator.Outcome.Allowed.class, second).message());
    }
}
