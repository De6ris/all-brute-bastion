import com.github.debris.brg.BastionRemnantGenerator;
import com.github.debris.brg.BastionRemnantGenerator.Bounds;
import net.minecraft.SharedConstants;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.data.worldgen.StructureFeatures;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.SimpleReloadableResourceManager;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.levelgen.StructureSettings;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.feature.StructureFeature;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager;
import net.minecraft.world.level.storage.LevelStorageSource;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Random;

class VanillaBastionProbe {
    public static void main(String[] args) throws Exception {
        SharedConstants.getCurrentVersion();
        Bootstrap.bootStrap();
        var registry = RegistryAccess.builtin();
        var feature = StructureFeatures.BASTION_REMNANT;
        var config = StructureSettings.DEFAULTS.get(StructureFeature.BASTION_REMNANT);
        var seedSource = new Random(999);
        var types = new HashSet<String>();
        var rotations = new HashSet<String>();
        int generated = 0;
        int rejected = 0;
        try (var resources = new SimpleReloadableResourceManager(PackType.SERVER_DATA);
             var storage = LevelStorageSource.createDefault(Path.of(args[1])).createAccess("probe")) {
            resources.add(new FilePackResources(Path.of(args[0]).toFile()));
            var templates = new StructureManager(resources, storage, DataFixers.getDataFixer());
            for (int i = 0; i < 128; i++) {
                long seed = seedSource.nextLong();
                int chunkX = seedSource.nextInt(-10, 11) * config.spacing();
                int chunkZ = seedSource.nextInt(-10, 11) * config.spacing();
                var potential = feature.feature.getPotentialFeatureChunk(config, seed, new WorldgenRandom(), chunkX, chunkZ);
                var biomeSource = MultiNoiseBiomeSource.Preset.NETHER.biomeSource(registry.registryOrThrow(Registry.BIOME_REGISTRY), seed);
                var biome = biomeSource.getNoiseBiome(potential.x * 4 + 2, 0, potential.z * 4 + 2);
                var expected = biome.getGenerationSettings().structures().stream().anyMatch(s -> s.get().feature == feature.feature)
                        ? feature.generate(registry, null, biomeSource, templates, seed, potential, biome, 0, config)
                        : null;
                var actual = BastionRemnantGenerator.generateAtChunk(seed, potential.x, potential.z);
                if ((expected != null && expected.isValid()) != actual.isPresent()) {
                    var librarySource = new com.seedfinding.mcbiome.source.NetherBiomeSource(
                            com.seedfinding.mccore.version.MCVersion.v1_16_5, seed);
                    throw new AssertionError("Start mismatch for seed " + seed + " at " + potential
                            + ", vanilla biome " + registry.registryOrThrow(Registry.BIOME_REGISTRY).getKey(biome)
                            + ", library biome " + librarySource.getBiomeForNoiseGen(potential.x * 4 + 2, 0, potential.z * 4 + 2)
                            + ", vanilla start " + (expected != null && expected.isValid()));
                }
                if (actual.isEmpty()) {
                    rejected++;
                    continue;
                }
                var tag = expected.createTag(potential.x, potential.z);
                var bastion = actual.orElseThrow();
                checkBox(tag, bastion.bounds());
                var pieces = tag.getList("Children", 10);
                check(pieces.size(), bastion.pieces().size());
                for (int j = 0; j < pieces.size(); j++) {
                    var piece = pieces.getCompound(j);
                    var simulated = bastion.pieces().get(j);
                    check(piece.getCompound("pool_element").getString("location"), simulated.template());
                    check(piece.getInt("PosX"), simulated.origin().getX());
                    check(piece.getInt("PosY"), simulated.origin().getY());
                    check(piece.getInt("PosZ"), simulated.origin().getZ());
                    check(piece.getString("rotation"), simulated.rotation().name());
                    check(piece.getInt("ground_level_delta"), simulated.groundLevelDelta());
                    checkBox(piece, simulated.bounds());
                    var junctions = piece.getList("junctions", 10);
                    check(junctions.size(), simulated.junctions().size());
                    for (int k = 0; k < junctions.size(); k++) {
                        var junction = junctions.getCompound(k);
                        var modeled = simulated.junctions().get(k);
                        check(junction.getInt("source_x"), modeled.sourceX());
                        check(junction.getInt("source_z"), modeled.sourceZ());
                        check(junction.getInt("source_ground_y"), modeled.sourceGroundY());
                        check(junction.getInt("delta_y"), modeled.deltaY());
                    }
                }
                types.add(bastion.pieces().getFirst().template());
                rotations.add(bastion.pieces().getFirst().rotation().name());
                generated++;
            }
        }
        check(4, types.size());
        check(4, rotations.size());
        System.out.printf("VANILLA CHECK: %d placements and %d rejected starts across all %d types and %d rotations%n",
                generated, rejected, types.size(), rotations.size());
    }

    private static void checkBox(CompoundTag tag, Bounds box) {
        check(Arrays.toString(tag.getIntArray("BB")), Arrays.toString(new int[]{
                box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ()}));
    }

    private static void check(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }
}
