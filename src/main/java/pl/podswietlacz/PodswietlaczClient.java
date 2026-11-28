package pl.podswietlacz;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class PodswietlaczClient implements ClientModInitializer {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("podswietlacz_frazy.json");

    private static final List<String> BANNED_PHRASES = new ArrayList<>();
    private static final LinkedList<AlertEntry> MINI_CHAT = new LinkedList<>();

    private static String lastSender = "";
    private static int consecutiveMessages = 0;

    private static final Pattern STRETCH_PATTERN = Pattern.compile("(.{1,6}?)\\1{3,}", Pattern.CASE_INSENSITIVE);

    private record AlertEntry(Text message, long timestamp) {}

    @Override
    public void onInitializeClient() {
        loadPhrases();

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            dispatcher.register(ClientCommandManager.literal("szukaj")
                .then(ClientCommandManager.literal("dodaj")
                    .then(ClientCommandManager.argument("fraza", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            String phrase = StringArgumentType.getString(ctx, "fraza").trim().toLowerCase(Locale.ROOT);
                            if (!phrase.isEmpty() && !BANNED_PHRASES.contains(phrase)) {
                                BANNED_PHRASES.add(phrase);
                                savePhrases();
                                ctx.getSource().sendFeedback(Text.literal("[Podświetlacz] Dodano frazę: ").formatted(Formatting.GREEN)
                                    .append(Text.literal(phrase).formatted(Formatting.YELLOW)));
                            } else {
                                ctx.getSource().sendFeedback(Text.literal("[Podświetlacz] Ta fraza już jest na liście.").formatted(Formatting.RED));
                            }
                            return 1;
                        })))
                .then(ClientCommandManager.literal("usun")
                    .then(ClientCommandManager.argument("fraza", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            String phrase = StringArgumentType.getString(ctx, "fraza").trim().toLowerCase(Locale.ROOT);
                            if (BANNED_PHRASES.remove(phrase)) {
                                savePhrases();
                                ctx.getSource().sendFeedback(Text.literal("[Podświetlacz] Usunięto frazę: ").formatted(Formatting.GREEN)
                                    .append(Text.literal(phrase).formatted(Formatting.YELLOW)));
                            } else {
                                ctx.getSource().sendFeedback(Text.literal("[Podświetlacz] Nie znaleziono takiej frazy.").formatted(Formatting.RED));
                            }
                            return 1;
                        })))
                .then(ClientCommandManager.literal("lista")
                    .executes(ctx -> {
                        if (BANNED_PHRASES.isEmpty()) {
                            ctx.getSource().sendFeedback(Text.literal("[Podświetlacz] Lista zakazanych fraz jest pusta.").formatted(Formatting.GRAY));
                        } else {
                            ctx.getSource().sendFeedback(Text.literal("[Podświetlacz] Zakazane frazy: " + String.join(", ", BANNED_PHRASES)).formatted(Formatting.AQUA));
                        }
                        return 1;
                    }))
            );
        });

        ClientReceiveMessageEvents.MODIFY_GAME.register((message, overlay) -> {
            if (overlay) return message;
            return processIncomingMessage(message);
        });

        ClientReceiveMessageEvents.MODIFY_CHAT.register((message, signedMessage, sender, params, receptionTimestamp) -> {
            return processIncomingMessage(message);
        });

        HudRenderCallback.EVENT.register((drawContext, tickCounter) -> renderMiniChat(drawContext));
    }

    private Text processIncomingMessage(Text original) {
        String raw = original.getString();
        if (raw.startsWith("[Podświetlacz]")) return original;

        String sender = extractSender(raw);
        String content = extractContent(raw);

        if (!sender.isEmpty()) {
            if (sender.equalsIgnoreCase(lastSender)) {
                consecutiveMessages++;
            } else {
                lastSender = sender;
                consecutiveMessages = 1;
            }
        }

        boolean isSpam = consecutiveMessages >= 6;
        boolean isStretch = hasStretchedText(content);
        boolean isBanned = hasBannedPhrase(content);

        if (!isSpam && !isStretch && !isBanned) {
            return original;
        }

        Formatting highlightColor;
        String tag;
        if (isBanned) {
            highlightColor = Formatting.RED;
            tag = "[FRAZA] ";
        } else if (isSpam) {
            highlightColor = Formatting.BLUE;
            tag = "[SPAM x" + consecutiveMessages + "] ";
        } else {
            highlightColor = Formatting.LIGHT_PURPLE;
            tag = "[PRZECIĄGANIE] ";
        }

        MutableText highlighted = Text.literal(tag).formatted(highlightColor, Formatting.BOLD)
            .append(Text.literal(raw).formatted(highlightColor));

        addToMiniChat(highlighted);

        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player != null) {
            client.player.playSound(SoundEvents.ENTITY_EXPERIENCE_ORB_PICKUP, 1.0f, 1.2f);
        }

        return highlighted;
    }

    private boolean hasStretchedText(String text) {
        Matcher matcher = STRETCH_PATTERN.matcher(text);
        while (matcher.find()) {
            if (matcher.group(0).length() >= 20) {
                return true;
            }
        }
        return false;
    }

    private boolean hasBannedPhrase(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String phrase : BANNED_PHRASES) {
            if (lower.contains(phrase)) {
                return true;
            }
        }
        return false;
    }

    private String extractSender(String raw) {
        int colonIdx = raw.indexOf(':');
        if (colonIdx > 0 && colonIdx < 45) {
            String prefix = raw.substring(0, colonIdx).trim();
            String[] parts = prefix.split("\\s+");
            return parts[parts.length - 1].replaceAll("[^a-zA-Z0-9_]", "");
        }
        int angleEnd = raw.indexOf('>');
        if (raw.startsWith("<") && angleEnd > 1 && angleEnd < 30) {
            return raw.substring(1, angleEnd).replaceAll("[^a-zA-Z0-9_]", "");
        }
        return "";
    }

    private String extractContent(String raw) {
        int colonIdx = raw.indexOf(':');
        if (colonIdx > 0 && colonIdx < 45) {
            return raw.substring(colonIdx + 1).trim();
        }
        int angleEnd = raw.indexOf('>');
        if (raw.startsWith("<") && angleEnd > 1 && angleEnd < 30) {
            return raw.substring(angleEnd + 1).trim();
        }
        return raw;
    }

    private void addToMiniChat(Text msg) {
        synchronized (MINI_CHAT) {
            MINI_CHAT.addFirst(new AlertEntry(msg, System.currentTimeMillis()));
            while (MINI_CHAT.size() > 8) {
                MINI_CHAT.removeLast();
            }
        }
    }

    private void renderMiniChat(DrawContext context) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player == null || client.options.hudHidden) return;

        boolean chatOpen = client.currentScreen instanceof ChatScreen;
        long now = System.currentTimeMillis();

        List<AlertEntry> visible = new ArrayList<>();
        synchronized (MINI_CHAT) {
            for (AlertEntry entry : MINI_CHAT) {
                if (chatOpen || (now - entry.timestamp()) < 25_000L) {
                    visible.add(entry);
                }
            }
        }

        if (visible.isEmpty()) return;

        TextRenderer textRenderer = client.textRenderer;
        int screenHeight = client.getWindow().getScaledHeight();

        float scale = 0.8f;
        int baseX = 4;
        int baseY = screenHeight - 195;

        context.getMatrices().pushMatrix();
        context.getMatrices().scale(scale, scale);

        int scaledX = (int) (baseX / scale);
        int currentY = (int) (baseY / scale);

        int headerY = currentY - (visible.size() * 11) - 12;
        context.fill(scaledX - 2, headerY - 2, scaledX + 330, currentY + 10, 0x77000000);
        context.drawTextWithShadow(textRenderer, Text.literal("▲ PODŚWIETLONE WIADOMOŚCI").formatted(Formatting.GOLD, Formatting.BOLD), scaledX, headerY, 0xFFFFFF);

        for (int i = visible.size() - 1; i >= 0; i--) {
            AlertEntry entry = visible.get(i);
            int y = currentY - ((visible.size() - 1 - i) * 11);
            context.drawTextWithShadow(textRenderer, entry.message(), scaledX, y, 0xFFFFFF);
        }

        context.getMatrices().popMatrix();
    }

    private void loadPhrases() {
        try {
            if (Files.exists(CONFIG_PATH)) {
                String json = Files.readString(CONFIG_PATH);
                Type listType = new TypeToken<List<String>>() {}.getType();
                List<String> loaded = GSON.fromJson(json, listType);
                if (loaded != null) {
                    BANNED_PHRASES.clear();
                    BANNED_PHRASES.addAll(loaded);
                }
            } else {
                savePhrases();
            }
        } catch (IOException ignored) {}
    }

    private void savePhrases() {
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            Files.writeString(CONFIG_PATH, GSON.toJson(BANNED_PHRASES));
        } catch (IOException ignored) {}
    }
}

