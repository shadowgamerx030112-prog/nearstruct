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
import java.util.HashSet;
import java.util.List;
import java.util.Set;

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
    private List<ResourceLocation> known = new ArrayList<>();          // все структуры с сервера
    private final Set<ResourceLocation> excluded = new HashSet<>();   // отключённые в настройках

    @Override
    public void onInitializeClient() {
        enabled = Files.exists(flag());
        loadExcluded();

        KeyMapping key = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "Ближайшие структуры", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, "Near Structures"));
        KeyMapping mouseKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "Таблица с курсором", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, "Near Structures"));
        KeyMapping settingsKey = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "Настройки структур", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_B, "Near Structures"));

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
            while (settingsKey.consumeClick()) {
                if (mc.screen == null) mc.setScreen(new SettingsScreen());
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

        ClientPlayNetworking.registerGlobalReceiver(NearMod.LIST, (mc, handler, buf, sender) -> {
            int n = buf.readVarInt();
            List<ResourceLocation> list = new ArrayList<>();
            for (int i = 0; i < n; i++) list.add(buf.readResourceLocation());
            mc.execute(() -> known = list);
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> {
            lines = new ArrayList<>();
            known = new ArrayList<>();
            dimension = null;
            searched = false;
        });
        HudRenderCallback.EVENT.register((graphics, delta) -> {
            // На экранах с курсором таблицу рисует сам экран
            Screen current = Minecraft.getInstance().screen;
            if (!(current instanceof NearScreen) && !(current instanceof SettingsScreen))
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
        else {
            var buf = PacketByteBufs.create();
            buf.writeVarInt(excluded.size());
            for (ResourceLocation id : excluded) buf.writeResourceLocation(id);
            ClientPlayNetworking.send(NearMod.REQUEST, buf);
        }
    }

    private static Path excludedFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("nearstruct.excluded");
    }

    private void loadExcluded() {
        try {
            if (!Files.exists(excludedFile())) return;
            for (String s : Files.readAllLines(excludedFile())) {
                ResourceLocation id = ResourceLocation.tryParse(s.trim());
                if (id != null) excluded.add(id);
            }
        } catch (IOException ignored) {
        }
    }

    private void saveExcluded() {
        try {
            Files.write(excludedFile(), excluded.stream().map(ResourceLocation::toString).sorted().toList());
        } catch (IOException ignored) {
        }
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

    // Настройки: какие структуры искать. Клик по строке включает или выключает поиск
    private class SettingsScreen extends Screen {
        private static final int PANEL_W = 300;
        private static final int ROW = 12;
        private int scroll;

        SettingsScreen() {
            super(Component.literal("Структуры для поиска"));
        }

        @Override
        public boolean isPauseScreen() {
            return false;
        }

        @Override
        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            if (keyCode == GLFW.GLFW_KEY_B) {
                onClose();
                return true;
            }
            return super.keyPressed(keyCode, scanCode, modifiers);
        }

        private int left() { return (width - PANEL_W) / 2; }
        private int top() { return 20; }
        private int bottom() { return height - 20; }
        private int listTop() { return top() + 26; }
        private int visibleRows() { return Math.max(1, (bottom() - listTop() - 4) / ROW); }

        @Override
        public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
            int left = left(), top = top(), bottom = bottom();
            g.fill(left, top, left + PANEL_W, bottom, 0xC0081A0C);
            g.renderOutline(left, top, PANEL_W, bottom - top, 0xFF2ECC40);
            g.drawCenteredString(font, "Структуры для поиска", width / 2, top + 6, 0x55FF55);
            g.drawCenteredString(font, "клик — вкл/выкл • колесо — прокрутка", width / 2, top + 16, 0x888888);

            if (known.isEmpty()) {
                g.drawCenteredString(font, "Нет данных: на сервере нет мода Near Structures",
                        width / 2, listTop() + 4, 0xFF5555);
                return;
            }
            int visible = visibleRows();
            scroll = Math.max(0, Math.min(scroll, known.size() - visible));
            for (int i = 0; i < visible && scroll + i < known.size(); i++) {
                ResourceLocation id = known.get(scroll + i);
                int y = listTop() + i * ROW;
                boolean on = !excluded.contains(id);
                if (mouseX >= left + 4 && mouseX < left + PANEL_W - 4 && mouseY >= y && mouseY < y + ROW)
                    g.fill(left + 4, y, left + PANEL_W - 4, y + ROW, 0x30FFFFFF);
                g.drawString(font, on ? "✔" : "✘", left + 10, y + 2, on ? 0x7CFF7C : 0xFF5555);
                String name = structureName(id).getString();
                if (font.width(name) > PANEL_W - 40) name = font.plainSubstrByWidth(name, PANEL_W - 40) + "…";
                g.drawString(font, name, left + 26, y + 2, on ? 0xFFFFFF : 0x777777);
            }
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (button == 0 && !known.isEmpty() && mouseY >= listTop()
                    && mouseX >= left() + 4 && mouseX < left() + PANEL_W - 4) {
                int idx = scroll + (int) ((mouseY - listTop()) / ROW);
                if (idx < known.size() && idx < scroll + visibleRows()) {
                    ResourceLocation id = known.get(idx);
                    if (!excluded.remove(id)) excluded.add(id);
                    saveExcluded();
                    return true;
                }
            }
            return super.mouseClicked(mouseX, mouseY, button);
        }

        @Override
        public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
            int max = Math.max(0, known.size() - visibleRows());
            scroll = Math.max(0, Math.min(scroll - (int) Math.signum(delta), max));
            return true;
        }
    }
}
