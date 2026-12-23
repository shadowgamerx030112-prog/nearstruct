package ru.nearstruct;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class NearClient implements ClientModInitializer {
    private record Line(Component name, String mod, BlockPos pos) {}
    // Кликабельная область названия на экране таблицы
    private record Hit(int x1, int y1, int x2, int y2, Line line) {}
    private static final double ARRIVE = 12;  // блоков по горизонтали

    private List<Line> lines = new ArrayList<>();
    private ResourceLocation dimension;
    private boolean enabled;   // по умолчанию таблица скрыта
    private boolean searched;
    private int total;
    private final List<Hit> hits = new ArrayList<>();

    @Override
    public void onInitializeClient() {
        enabled = Files.exists(flag());

        KeyMapping key = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "Ближайшие структуры", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, "Near Structures"));
        KeyMapping mouseKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "Таблица с курсором", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, "Near Structures"));

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) ->
            dispatcher.register(ClientCommandManager.literal("near")
                .executes(ctx -> { search(); return 1; })
                .then(ClientCommandManager.literal("on").executes(ctx -> {
                    setEnabled(true);
                    ctx.getSource().sendFeedback(Component.literal("§aТаблица включена. Поиск: /near или K, курсор: G"));
                    return 1;
                }))
                .then(ClientCommandManager.literal("off").executes(ctx -> {
                    setEnabled(false);
                    ctx.getSource().sendFeedback(Component.literal("§7Таблица выключена. Включить: /near on"));
                    return 1;
                }))));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (key.consumeClick()) {
                if (Screen.hasShiftDown()) setEnabled(false);
                else search();
            }
            while (mouseKey.consumeClick()) {
                if (mc.screen != null) continue;
                if (!enabled) {
                    if (mc.player != null)
                        mc.player.displayClientMessage(Component.literal("§eСначала включите таблицу: /near on"), false);
                } else {
                    mc.setScreen(new NearScreen());
                }
            }
            // Дошли до структуры: убираем строку (следующий поиск найдёт её снова)
            if (enabled && mc.player != null && mc.player.level().dimension().location().equals(dimension))
                lines.removeIf(l -> Math.hypot(l.pos.getX() - mc.player.getX(),
                        l.pos.getZ() - mc.player.getZ()) <= ARRIVE);
        });

        ClientPlayNetworking.registerGlobalReceiver(NearMod.RESULT, (mc, handler, buf, sender) -> {
            List<Line> result = new ArrayList<>();
            ResourceLocation dim = buf.readResourceLocation();
            int n = buf.readVarInt();
            for (int i = 0; i < n; i++) {
                ResourceLocation id = buf.readResourceLocation();
                result.add(new Line(structureName(id), id.getNamespace(), buf.readBlockPos()));
            }
            mc.execute(() -> {
                lines = result;
                total = result.size();
                dimension = dim;
                searched = true;
            });
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> {
            lines = new ArrayList<>();
            dimension = null;
            searched = false;
        });
        HudRenderCallback.EVENT.register((graphics, delta) -> {
            // На экране с курсором таблицу рисует сам экран
            if (!(Minecraft.getInstance().screen instanceof NearScreen))
                drawTable(graphics, -1, -1, false);
        });
    }

    private static Component structureName(ResourceLocation id) {
        String path = id.getPath();
        String pretty = path.substring(path.lastIndexOf('/') + 1).replace('_', ' ');
        return Component.translatableWithFallback(
                "nearstruct.s." + id.getNamespace() + "." + path.replace('/', '.'), pretty);
    }

    private static Path flag() {
        return FabricLoader.getInstance().getConfigDir().resolve("nearstruct.enabled");
    }

    private void setEnabled(boolean value) {
        enabled = value;
        try {
            if (!value) Files.deleteIfExists(flag());
            else if (!Files.exists(flag())) Files.createFile(flag());
        } catch (IOException ignored) {
        }
    }

    private void search() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        if (!enabled)
            mc.player.displayClientMessage(Component.literal("§eСначала включите таблицу: /near on"), false);
        else if (!ClientPlayNetworking.canSend(NearMod.REQUEST))
            mc.player.displayClientMessage(Component.literal("§cНа сервере нет мода Near Structures"), false);
        else
            ClientPlayNetworking.send(NearMod.REQUEST, PacketByteBufs.empty());
    }

    private static String dimensionName(ResourceLocation id) {
        return switch (id.toString()) {
            case "minecraft:overworld" -> "Обычный мир";
            case "minecraft:the_nether" -> "Незер";
            case "minecraft:the_end" -> "Энд";
            default -> id.toString();
        };
    }

    private boolean inDimension(Minecraft mc) {
        return mc.player != null && dimension != null && mc.player.level().dimension().location().equals(dimension);
    }

    // Рисует таблицу; при interactive запоминает области названий для клика мышью
    private void drawTable(GuiGraphics g, int mouseX, int mouseY, boolean interactive) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.renderDebug || !enabled) return;
        Font font = mc.font;
        if (interactive) hits.clear();

        String title = !searched ? "Нажмите K или введите /near"
                : (total == 0 ? "Рядом структур не найдено"
                : lines.isEmpty() ? "Все структуры посещены"
                : "Ближайшие структуры") + " • " + dimensionName(dimension);
        boolean sameDimension = inDimension(mc);
        List<Component> rows = new ArrayList<>();
        for (Line l : lines) {
            int dist = (int) Math.hypot(l.pos.getX() - mc.player.getX(), l.pos.getZ() - mc.player.getZ());
            rows.add(Component.empty()
                    .append(l.name.copy().withStyle(s -> s.withColor(0x7CFF7C)))
                    .append(Component.literal(" [" + l.mod + "]").withStyle(s -> s.withColor(0x888888)))
                    .append(Component.literal("  X " + l.pos.getX() + "  Y ~" + l.pos.getY() + "  Z " + l.pos.getZ()))
                    .append(Component.literal(sameDimension ? "  " + dist + " м" : "  (другое измерение)")
                            .withStyle(s -> s.withColor(0xFFD75F))));
        }

        int width = font.width(title);
        for (Component row : rows) width = Math.max(width, font.width(row));
        int w = width + 16, h = 22 + rows.size() * 12;
        int x = (g.guiWidth() - w) / 2;
        // Ниже подсказки Jade, чтобы она не закрывала заголовок
        int y = FabricLoader.getInstance().isModLoaded("jade") ? 40 : 6;

        g.fill(x, y, x + w, y + h, 0xC0081A0C);
        g.renderOutline(x, y, w, h, 0xFF2ECC40);
        g.renderOutline(x + 1, y + 1, w - 2, h - 2, 0xFF166B20);
        g.drawCenteredString(font, title, x + w / 2, y + 6, 0x55FF55);
        for (int i = 0; i < rows.size(); i++) {
            int rowY = y + 19 + i * 12;
            g.drawString(font, rows.get(i), x + 8, rowY, 0xFFFFFF);
            if (interactive && i < lines.size()) {
                Line l = lines.get(i);
                int x1 = x + 8, x2 = x1 + font.width(l.name), y1 = rowY, y2 = rowY + 9;
                hits.add(new Hit(x1, y1, x2, y2, l));
                if (mouseX >= x1 && mouseX < x2 && mouseY >= y1 && mouseY < y2)
                    g.fill(x1, y2, x2, y2 + 1, 0xFF7CFF7C);  // подчёркивание под наведённым названием
            }
        }
    }

    // Телепорт через /tp: сервер принимает команду только от оператора
    private void teleport(Line l) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.getConnection() == null) return;
        if (!inDimension(mc)) {
            mc.player.displayClientMessage(Component.literal("§cЭта структура в другом измерении"), false);
            return;
        }
        // sendCommand не пишет команду в чат
        mc.getConnection().sendCommand("tp @s " + l.pos.getX() + " " + l.pos.getY() + " " + l.pos.getZ());
        mc.setScreen(null);
    }

    // Экран с курсором: открывается клавишей G, по клику на название телепортирует
    private class NearScreen extends Screen {
        NearScreen() {
            super(Component.literal("Ближайшие структуры"));
        }

        @Override
        public boolean isPauseScreen() {
            return false;  // в одиночной игре мир не останавливается
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if (keyCode == GLFW.GLFW_KEY_G) {
                onClose();
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }

        @Override
        public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            drawTable(g, mouseX, mouseY, true);
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button == 0) {
                for (Hit h : hits) {
                    if (mouseX >= h.x1() && mouseX < h.x2() && mouseY >= h.y1() && mouseY < h.y2()) {
                        teleport(h.line());
                        return true;
                    }
                }
            }
            return super.mouseClicked(mouseX, mouseY, button);
        }
    }
}
