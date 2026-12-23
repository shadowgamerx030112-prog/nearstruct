package ru.nearstruct;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

public class NearClient implements ClientModInitializer {
    private record Line(Component name, String mod, BlockPos pos) {}
    private List<Line> lines = new ArrayList<>();
    private ResourceLocation dimension;
    private boolean visible;

    @Override
    public void onInitializeClient() {
        KeyMapping key = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "Ближайшие структуры", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, "Near Structures"));

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (key.consumeClick()) {
                if (mc.player == null) continue;
                if (Screen.hasShiftDown()) visible = false;  // Shift+K прячет
                else ClientPlayNetworking.send(NearMod.REQUEST, PacketByteBufs.empty());
            }
        });

        ClientPlayNetworking.registerGlobalReceiver(NearMod.RESULT, (mc, handler, buf, sender) -> {
            List<Line> result = new ArrayList<>();
            ResourceLocation dim = buf.readResourceLocation();
            int n = buf.readVarInt();
            for (int i = 0; i < n; i++)
                result.add(new Line(buf.readComponent(), buf.readUtf(), buf.readBlockPos()));
            mc.execute(() -> {
                lines = result;
                dimension = dim;
                visible = true;
            });
        });

        ClientPlayConnectionEvents.DISCONNECT.register((handler, mc) -> visible = false);
        HudRenderCallback.EVENT.register((graphics, delta) -> render(graphics));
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
        if (mc.player == null || mc.options.renderDebug || !visible) return;
        Font font = mc.font;

        String title = (lines.isEmpty() ? "Рядом структур не найдено" : "Ближайшие структуры")
                + " • " + dimensionName(dimension);
        boolean sameDimension = mc.player.level().dimension().location().equals(dimension);
        List<Component> rows = new ArrayList<>();
        for (Line l : lines) {
            int dist = (int) Math.hypot(l.pos.getX() - mc.player.getX(), l.pos.getZ() - mc.player.getZ());
            rows.add(Component.empty()
                    .append(l.name.copy().withStyle(s -> s.withColor(0x7CFF7C)))
                    .append(Component.literal(" [" + l.mod + "]").withStyle(s -> s.withColor(0x888888)))
                    .append(Component.literal("  X " + l.pos.getX() + "  Y ~" + l.pos.getY() + "  Z " + l.pos.getZ()))
                    .append(Component.literal(sameDimension ? "  " + dist + " м" : "  (другое измерение)").withStyle(s -> s.withColor(0xFFD75F))));
        }

        int width = font.width(title);
        for (Component row : rows) width = Math.max(width, font.width(row));
        int w = width + 16, h = 22 + rows.size() * 12;
        int x = (g.guiWidth() - w) / 2, y = 6;

        g.fill(x, y, x + w, y + h, 0xC0081A0C);
        g.renderOutline(x, y, w, h, 0xFF2ECC40);
        g.renderOutline(x + 1, y + 1, w - 2, h - 2, 0xFF166B20);
        g.drawCenteredString(font, title, x + w / 2, y + 6, 0x55FF55);
        for (int i = 0; i < rows.size(); i++)
            g.drawString(font, rows.get(i), x + 8, y + 19 + i * 12, 0xFFFFFF);
    }
}
