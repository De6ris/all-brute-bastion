import com.github.debris.brg.BastionRemnantGenerator;
import com.seedfinding.mccore.rand.ChunkRand;
import com.seedfinding.mccore.version.MCVersion;
import com.seedfinding.mcfeature.structure.BastionRemnant;
import com.seedfinding.mcreversal.CarverReverser;

import java.util.ArrayList;
import java.util.Comparator;

class HitWorldFinder {
    private record Chunk(int x, int z) {
        long distanceSquared() {
            return (long) x * x + (long) z * z;
        }
    }

    public static void main(String[] args) {
        if (args.length != 4 && args.length != 5) {
            throw new IllegalArgumentException("Use SEARCH_INDEX CARVER_SEED EXPECTED_PIECES MAX_CHUNK [CHUNK_ALIGNMENT]");
        }
        long index = Long.parseLong(args[0]), carver = Long.parseLong(args[1]);
        int expectedPieces = Integer.parseInt(args[2]), limit = Integer.parseInt(args[3]);
        int alignment = args.length == 5 ? Integer.parseInt(args[4]) : 1;
        if (expectedPieces <= 0 || limit < 0 || limit > 1_875_000 || alignment < 1) {
            throw new IllegalArgumentException("Expected a positive piece count, a valid chunk radius and a positive alignment");
        }
        var version = MCVersion.v1_16_5;
        var random = new ChunkRand();
        var feature = new BastionRemnant(version);
        var chunks = new ArrayList<Chunk>();
        int first = -(limit / alignment * alignment);
        for (int x = first; x <= limit; x += alignment) {
            for (int z = first; z <= limit; z += alignment) {
                if (Math.floorMod(x, 27) < 23 && Math.floorMod(z, 27) < 23) chunks.add(new Chunk(x, z));
            }
        }
        chunks.sort(Comparator.comparingLong(Chunk::distanceSquared));
        int looked = 0;
        for (Chunk chunk : chunks) {
            looked++;
            for (long world : CarverReverser.reverse(carver, chunk.x, chunk.z, random, version)) {
                if (random.setCarverSeed(world, chunk.x, chunk.z, version) != carver) {
                    throw new AssertionError("Invalid inverse");
                }
                var at = feature.getInRegion(world, Math.floorDiv(chunk.x, 27), Math.floorDiv(chunk.z, 27), random);
                if (at == null || at.getX() != chunk.x || at.getZ() != chunk.z) continue;
                var layout = BastionRemnantGenerator.generateAtChunk(world, chunk.x, chunk.z);
                if (layout.isEmpty() || layout.get().pieces().size() != expectedPieces) continue;
                long brutes = layout.get().mobs().stream().filter(m -> m.entityId().equals("minecraft:piglin_brute")).count();
                long ordinary = layout.get().mobs().stream().filter(m -> m.entityId().equals("minecraft:piglin")).count();
                if (brutes == 0 || ordinary != 0) continue;
                System.out.printf("%d\t%d\t%d\t%d\t%d%n", index, carver, world, chunk.x * 16, chunk.z * 16);
                return;
            }
        }
        throw new IllegalStateException("No world match within " + limit + " chunks after checking " + looked + " starts");
    }
}
