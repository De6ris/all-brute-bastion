import com.github.debris.brg.BastionRemnantGenerator;
import com.seedfinding.mccore.rand.ChunkRand;
import com.seedfinding.mccore.version.MCVersion;
import com.seedfinding.mcfeature.structure.BastionRemnant;
import com.seedfinding.mcreversal.CarverReverser;

class CarverLayoutRecovery {
    public static void main(String[] args) {
        boolean verify = args[0].equals("verify");
        boolean worldMode = args[0].equals("world");
        if (!verify && !worldMode && !args[0].equals("recover")) {
            throw new IllegalArgumentException("Use verify WORLD CX CZ, world WORLD CX CZ, or recover CARVER MIN_CX MIN_CZ MAX_CX MAX_CZ");
        }
        long seed = Long.parseLong(args[1]);
        int x0 = Integer.parseInt(args[2]), z0 = Integer.parseInt(args[3]);
        if (worldMode) {
            var layout = BastionRemnantGenerator.generateAtChunk(seed, x0, z0);
            if (layout.isEmpty() || !BastionRemnantGenerator.hasOnlyBrutes(seed, x0, z0)) {
                throw new IllegalStateException("World did not generate an all-brute bastion here");
            }
            System.out.printf("WORLD\t%d\t%d\t%d\t%s%n", seed, x0 * 16, z0 * 16,
                    layout.orElseThrow().pieces().getFirst().template());
            return;
        }
        int x1 = verify ? x0 : Integer.parseInt(args[4]);
        int z1 = verify ? z0 : Integer.parseInt(args[5]);
        var version = MCVersion.v1_16_5;
        var rand = new ChunkRand();
        long carver = verify ? rand.setCarverSeed(seed, x0, z0, version) : seed;
        var feature = new BastionRemnant(version);
        int preimages = 0;
        int accepted = 0;
        boolean foundControl = false;
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                var seeds = x == 0 && z == 0 ? java.util.List.of(carver)
                        : CarverReverser.reverse(carver, x, z, rand, version);
                for (long world : seeds) {
                    if (rand.setCarverSeed(world, x, z, version) != carver) {
                        throw new AssertionError("Carver-seed inversion mismatch");
                    }
                    preimages++;
                    foundControl |= world == seed;
                    var pos = feature.getInRegion(world, Math.floorDiv(x, 27), Math.floorDiv(z, 27), rand);
                    if (pos == null || pos.getX() != x || pos.getZ() != z) continue;
                    var layout = BastionRemnantGenerator.generateAtChunk(world, x, z);
                    if (layout.isEmpty()) continue;
                    if (!verify && !BastionRemnantGenerator.hasOnlyBrutes(world, x, z)) continue;
                    System.out.printf("WORLD\t%d\t%d\t%d\t%s%n", world, x * 16, z * 16,
                            layout.orElseThrow().pieces().getFirst().template());
                    accepted++;
                }
            }
        }
        if (verify && (!foundControl || accepted == 0)) throw new AssertionError("Control was not recovered");
        System.out.printf("CARVER\t%d\t%d preimages\t%d valid starts%n", carver, preimages, accepted);
    }
}
