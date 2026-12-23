package ru.nearstruct;

import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.LegacyRandomSource;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.placement.*;

import java.util.*;

/** Перебирает возможные места структур от ближних к дальним, не загружая чанки. */
public class Search {
    private static final int RADIUS = 128;        // в чанках (2048 блоков)
    private static final int CUSTOM_RADIUS = 32;  // для нестандартных типов размещения
    private static final int COUNT = 5;

    private record Candidate(StructureSet set, ChunkPos chunk, BlockPos pos, long dist) {}
    private record Found(ResourceLocation id, BlockPos pos) {}

    private final ServerPlayer player;
    private final ServerLevel level;
    private final ChunkGeneratorStructureState state;
    private final BlockPos origin;
    private final PriorityQueue<Candidate> queue = new PriorityQueue<>(Comparator.comparingLong(Candidate::dist));
    private final List<Found> found = new ArrayList<>();

    Search(ServerPlayer player) {
        this.player = player;
        this.level = player.serverLevel();
        this.state = level.getChunkSource().getGeneratorState();
        this.origin = player.blockPosition();
        if (!level.getServer().getWorldData().worldGenOptions().generateStructures()) return;
        state.ensureStructuresGenerated();
        ChunkPos center = new ChunkPos(origin);

        for (Holder<StructureSet> holder : state.possibleStructureSets()) {
            StructureSet set = holder.value();
            StructurePlacement placement = set.placement();
            if (placement instanceof ConcentricRingsStructurePlacement rings) {
                List<ChunkPos> positions = state.getRingPositionsFor(rings);
                if (positions != null) positions.forEach(c -> add(set, c));
            } else if (placement instanceof RandomSpreadStructurePlacement spread) {
                int step = spread.spacing();
                int r = RADIUS / step + 1;
                for (int x = -r; x <= r; x++)
                    for (int z = -r; z <= r; z++)
                        add(set, spread.getPotentialStructureChunk(state.getLevelSeed(),
                                center.x + x * step, center.z + z * step));
            } else {
                for (int x = -CUSTOM_RADIUS; x <= CUSTOM_RADIUS; x++)
                    for (int z = -CUSTOM_RADIUS; z <= CUSTOM_RADIUS; z++)
                        add(set, new ChunkPos(center.x + x, center.z + z));
            }
        }
    }

    private void add(StructureSet set, ChunkPos chunk) {
        BlockPos pos = set.placement().getLocatePos(chunk);
        long dx = pos.getX() - origin.getX(), dz = pos.getZ() - origin.getZ();
        queue.add(new Candidate(set, chunk, pos, dx * dx + dz * dz));
    }

    /** @return true, когда поиск закончен */
    boolean tick(long deadline) {
        if (player.hasDisconnected()) return true;
        while (found.size() < COUNT && !queue.isEmpty()) {
            check(queue.poll());
            if (System.nanoTime() > deadline) return false;
        }
        send();
        return true;
    }

    private void check(Candidate c) {
        try {
            if (!c.set.placement().isStructureChunk(state, c.chunk.x, c.chunk.z)) return;
        } catch (Exception e) {
            return;
        }
        // Тот же взвешенный выбор, что и у самой игры
        List<StructureSet.StructureSelectionEntry> list = new ArrayList<>(c.set.structures());
        WorldgenRandom random = new WorldgenRandom(new LegacyRandomSource(0L));
        random.setLargeFeatureSeed(state.getLevelSeed(), c.chunk.x, c.chunk.z);
        int total = list.stream().mapToInt(StructureSet.StructureSelectionEntry::weight).sum();
        while (!list.isEmpty()) {
            int i = 0;
            if (list.size() > 1) {
                int roll = random.nextInt(total);
                for (; i < list.size() - 1; i++) {
                    roll -= list.get(i).weight();
                    if (roll < 0) break;
                }
            }
            StructureSet.StructureSelectionEntry entry = list.remove(i);
            total -= entry.weight();
            if (tryStructure(entry.structure(), c)) return;
        }
    }

    private boolean tryStructure(Holder<Structure> holder, Candidate c) {
        try {
            Structure structure = holder.value();
            ServerChunkCache cache = level.getChunkSource();
            StructureStart start = structure.generate(level.registryAccess(), cache.getGenerator(),
                    cache.getGenerator().getBiomeSource(), cache.randomState(),
                    level.getServer().getStructureManager(), state.getLevelSeed(), c.chunk, 0, level,
                    structure.biomes()::contains);
            if (!start.isValid()) return false;
            ResourceLocation id = holder.unwrapKey().map(k -> k.location()).orElse(null);
            if (id == null) return false;
            int y = start.getBoundingBox().getCenter().getY();
            found.add(new Found(id, new BlockPos(c.pos.getX(), y, c.pos.getZ())));
            return true;
        } catch (Exception e) {
            return false; // сломанная структура из мода не должна ронять поиск
        }
    }

    private void send() {
        FriendlyByteBuf buf = PacketByteBufs.create();
        buf.writeResourceLocation(level.dimension().location());
        buf.writeVarInt(found.size());
        for (Found f : found) {
            String path = f.id.getPath();
            String pretty = path.substring(path.lastIndexOf('/') + 1).replace('_', ' ');
            if (path.contains("/")) pretty += " (" + path.substring(0, path.indexOf('/')).replace('_', ' ') + ")";
            pretty = Character.toUpperCase(pretty.charAt(0)) + pretty.substring(1);
            buf.writeComponent(Component.translatableWithFallback(
                    "structure." + f.id.getNamespace() + "." + path.replace('/', '.'), pretty));
            buf.writeUtf(f.id.getNamespace());
            buf.writeBlockPos(f.pos);
        }
        ServerPlayNetworking.send(player, NearMod.RESULT, buf);
    }
}
