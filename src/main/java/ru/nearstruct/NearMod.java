package ru.nearstruct;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.*;

public class NearMod implements ModInitializer {
    public static final ResourceLocation REQUEST = new ResourceLocation("nearstruct", "request");
    public static final ResourceLocation RESULT = new ResourceLocation("nearstruct", "result");
    public static final ResourceLocation LIST = new ResourceLocation("nearstruct", "list");
    private static final Map<UUID, Search> SEARCHES = new LinkedHashMap<>();

    @Override
    public void onInitialize() {
        // Запрос: список структур, которые игрок отключил в настройках, и поиск без них
        // Сначала идут отключённые структуры, потом места, где игрок уже был
        ServerPlayNetworking.registerGlobalReceiver(REQUEST, (server, player, handler, buf, sender) -> {
            Set<ResourceLocation> excluded = readIds(buf);
            List<Search.Visit> visits = readVisits(buf);
            server.execute(() -> start(player, excluded, visits));
        });

        // Сразу после входа отправляем игроку все структуры, которые можно искать
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            if (!ServerPlayNetworking.canSend(handler.getPlayer(), LIST)) return;
            List<ResourceLocation> all = allStructures(server);
            FriendlyByteBuf buf = PacketByteBufs.create();
            buf.writeVarInt(all.size());
            for (ResourceLocation id : all) buf.writeResourceLocation(id);
            ServerPlayNetworking.send(handler.getPlayer(), LIST, buf);
        });

        // Не больше ~20 мс за тик на все поиски, чтобы игра не зависала
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (SEARCHES.isEmpty()) return;
            long slice = 20_000_000L / SEARCHES.size();
            SEARCHES.values().removeIf(s -> s.tick(System.nanoTime() + slice));
        });

        ServerLifecycleEvents.SERVER_STOPPED.register(server -> SEARCHES.clear());
    }

    private static void start(ServerPlayer player, Set<ResourceLocation> excluded, List<Search.Visit> visits) {
        if (SEARCHES.containsKey(player.getUUID())) return;
        player.displayClientMessage(Component.literal("§aИщу структуры..."), true);
        SEARCHES.put(player.getUUID(), new Search(player, excluded, visits));
    }

    // Все структуры, которые встречаются в структурных наборах мира (без повторов, по алфавиту)
    private static List<ResourceLocation> allStructures(MinecraftServer server) {
        Set<ResourceLocation> ids = new TreeSet<>();
        server.registryAccess().registryOrThrow(Registries.STRUCTURE_SET).forEach(set ->
                set.structures().forEach(entry ->
                        entry.structure().unwrapKey().ifPresent(k -> ids.add(k.location()))));
        return new ArrayList<>(ids);
    }

    private static Set<ResourceLocation> readIds(FriendlyByteBuf buf) {
        Set<ResourceLocation> ids = new HashSet<>();
        int n = buf.readVarInt();
        for (int i = 0; i < n; i++) ids.add(buf.readResourceLocation());
        return ids;
    }

    private static List<Search.Visit> readVisits(FriendlyByteBuf buf) {
        int n = buf.readVarInt();
        List<Search.Visit> visits = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            ResourceLocation dim = buf.readResourceLocation();
            int x = buf.readInt();
            int z = buf.readInt();
            visits.add(new Search.Visit(dim, x, z));
        }
        return visits;
    }
}
