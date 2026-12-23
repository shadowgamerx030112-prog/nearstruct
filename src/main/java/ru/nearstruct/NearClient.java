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
    private static final double ARRIVE = 12;  // блоков по горизонтали

    private List<Line> lines = new ArrayList<>();
    private ResourceLocation dimension;
    private boolean enabled;   // по умолчанию таблица скрыта
    private boolean searched;
    private int total;

    @Override
    public void onInitializeClient() {
        enabled = Files.exists(flag());

        KeyMapping key = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "Ближайшие структуры", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, "Near Structures"));

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) ->
            dispatcher.register(ClientCommandManager.literal("near")
                .executes(ctx -> { search(); return 1; })
                .then(ClientCommandManager.literal("on").executes(ctx -> {
                    setEnabled(true);
                    ctx.getSource().sendFeedback(Component.literal("§aТаблица включена. Поиск: /near или K"));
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
        HudRenderCallback.EVENT.register((graphics, delta) -> render(graphics));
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

    private void render(GuiGraphics g) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.renderDebug || !enabled) return;
        Font font = mc.font;

        String title = !searched ? "Нажмите K или введите /near"
                : (total == 0 ? "Рядом структур не найдено"
                : lines.isEmpty() ? "Все структуры посещены"
                : "Ближайшие структуры") + " • " + dimensionName(dimension);
        boolean sameDimension = dimension != null && mc.player.level().dimension().location().equals(dimension);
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
        for (int i = 0; i < rows.size(); i++)
            g.drawString(font, rows.get(i), x + 8, y + 19 + i * 12, 0xFFFFFF);
    }
}
