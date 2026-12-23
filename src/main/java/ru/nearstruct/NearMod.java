package ru.nearstruct;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

import java.util.*;

public class NearMod implements ModInitializer {
    public static final ResourceLocation REQUEST = new ResourceLocation("nearstruct", "request");
    public static final ResourceLocation RESULT = new ResourceLocation("nearstruct", "result");
    private static final Map<UUID, Search> SEARCHES = new LinkedHashMap<>();

    @Override
    public void onInitialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, env) ->
            dispatcher.register(Commands.literal("near").executes(ctx -> {
                start(ctx.getSource().getPlayerOrException());
                return 1;
            })));

        ServerPlayNetworking.registerGlobalReceiver(REQUEST, (server, player, handler, buf, sender) ->
            server.execute(() -> start(player)));

        // Не больше ~20 мс за тик на все поиски, чтобы игра не зависала
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (SEARCHES.isEmpty()) return;
            long slice = 20_000_000L / SEARCHES.size();
            SEARCHES.values().removeIf(s -> s.tick(System.nanoTime() + slice));
        });

        ServerLifecycleEvents.SERVER_STOPPED.register(server -> SEARCHES.clear());
    }

    private static void start(ServerPlayer player) {
        if (SEARCHES.containsKey(player.getUUID())) return;
        player.displayClientMessage(Component.literal("§aИщу структуры..."), true);
        SEARCHES.put(player.getUUID(), new Search(player));
    }
}
