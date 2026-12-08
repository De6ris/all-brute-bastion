import com.github.debris.brg.BastionRemnantGenerator;
import com.github.debris.brg.BastionRemnantGenerator.Bastion;
import com.seedfinding.mcbiome.source.NetherBiomeSource;
import com.seedfinding.mccore.rand.ChunkRand;
import com.seedfinding.mccore.version.MCVersion;
import com.seedfinding.mcfeature.structure.BastionRemnant;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

class AllBruteSearch {
    private static final MCVersion VERSION = MCVersion.v1_16_5;
    private static final long MASK = (1L << 48) - 1;
    private static final String PIGLIN = "minecraft:piglin";
    private static final String BRUTE = "minecraft:piglin_brute";

    public static void main(String[] args) throws Exception {
        long start = Long.parseLong(args[0]);
        long count = Long.parseLong(args[1]);
        int threads = Integer.parseInt(args[2]);
        int regionX = Integer.parseInt(args[3]);
        int regionZ = Integer.parseInt(args[4]);
        String mode = args[5];
        long time = System.nanoTime();
        List<Callable<Counts>> tasks = new ArrayList<>();
        for (int worker = 0; worker < threads; worker++) {
            long first = start + count * worker / threads;
            long last = start + count * (worker + 1) / threads;
            tasks.add(() -> search(first, last, regionX, regionZ, mode));
        }
        long candidates = 0, layoutHits = 0, worldHits = 0;
        try (var pool = Executors.newFixedThreadPool(threads)) {
            for (var job : pool.invokeAll(tasks)) {
                Counts result = job.get();
                candidates += result.candidates;
                layoutHits += result.layoutHits;
                worldHits += result.worldHits;
            }
        }
        double seconds = (System.nanoTime() - time) / 1e9;
        System.out.printf("DONE\t%s\t%d\t%d\t%d\t%d\t%.3f s\t%.0f seeds/s%n",
                mode, count, candidates, layoutHits, worldHits, seconds, count / seconds);
    }

    private static Counts search(long first, long last, int regionX, int regionZ, String mode) {
        BastionRemnant feature = new BastionRemnant(VERSION);
        ChunkRand rand = new ChunkRand();
        long candidates = 0, layoutHits = 0, worldHits = 0;
        for (long index = first; index < last; index++) {
            long seed = mix48(index);
            var chunk = feature.getInRegion(seed, regionX, regionZ, rand);
            if (chunk == null) {
                continue;
            }
            candidates++;
            int x = chunk.getX();
            int z = chunk.getZ();
            Bastion layout = mode.equals("fast") ? null : BastionRemnantGenerator.generateLayout(seed, x, z);
            if (mode.equals("trace")) {
                int firstPiglin = layout.mobs().stream().filter(m -> m.entityId().equals(PIGLIN))
                        .mapToInt(m -> m.pieceIndex() + 1).findFirst().orElse(layout.pieces().size());
                String root = layout.pieces().getFirst().template();
                int type = root.contains("/units/") ? 0 : root.contains("/hoglin_stable/") ? 1
                        : root.contains("/treasure/") ? 2 : 3;
                System.out.printf("CHECK\t%d\t%d\t%d\t%d\t%d\t%d\t%d%n",
                        index, seed, x, z, type, firstPiglin, matches(layout) ? 1 : 0);
                continue;
            }
            boolean match = layout != null && matches(layout);
            if (layout == null || mode.equals("check")) {
                boolean fastMatch = BastionRemnantGenerator.hasOnlyBrutes(seed, x, z);
                if (layout != null && match != fastMatch) {
                    throw new AssertionError("Predicate disagrees with full layout for " + seed + " at " + chunk);
                }
                match = fastMatch;
            }
            if (!match) {
                continue;
            }
            layoutHits++;
            var biome = new NetherBiomeSource(VERSION, seed).getBiomeForNoiseGen(x * 4 + 2, 0, z * 4 + 2);
            boolean validBiome = feature.isValidBiome(biome);
            if (validBiome) {
                worldHits++;
            }
            if (layout == null) {
                layout = BastionRemnantGenerator.generateLayout(seed, x, z);
                if (!matches(layout)) {
                    throw new AssertionError("False positive at " + seed + " at " + chunk);
                }
            }
            String towers = layout.pieces().stream()
                    .filter(p -> p.template().contains("/ramparts/") || p.template().contains("/walls/side_wall"))
                    .map(p -> p.template().substring(p.template().lastIndexOf('/') + 1))
                    .sorted().collect(Collectors.joining(","));
            long brutes = layout.mobs().stream().filter(m -> m.entityId().equals(BRUTE)).count();
            long hoglins = layout.mobs().stream().filter(m -> m.entityId().equals("minecraft:hoglin")).count();
            System.out.printf("HIT\t%d\t%d\t%d\t%d\t%b\t%s\t%s\t%d\t%d\t%d\t%s%n", index, seed, x, z,
                    validBiome, biome.getName(), layout.pieces().getFirst().template(), layout.pieces().size(), brutes, hoglins, towers);
        }
        return new Counts(candidates, layoutHits, worldHits);
    }

    private static boolean matches(Bastion bastion) {
        return bastion.mobs().stream().noneMatch(m -> m.entityId().equals(PIGLIN))
                && bastion.mobs().stream().anyMatch(m -> m.entityId().equals(BRUTE));
    }

    private static long mix48(long index) {
        long seed = index & MASK;
        seed = ((seed ^ (seed >>> 23)) * 0xBF58476D1CE4E5B9L) & MASK;
        seed = ((seed ^ (seed >>> 21)) * 0x94D049BB133111EBL) & MASK;
        return seed ^ (seed >>> 24);
    }

    private record Counts(long candidates, long layoutHits, long worldHits) {
    }
}
