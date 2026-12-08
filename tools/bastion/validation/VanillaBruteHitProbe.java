import com.github.debris.brg.BastionRemnantGenerator;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.data.worldgen.StructureFeatures;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.FilePackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.SimpleReloadableResourceManager;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.StructureSettings;
import net.minecraft.world.level.levelgen.feature.StructureFeature;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureManager;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.phys.Vec3;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;

class VanillaBruteHitProbe {
    private record Mob(String id, double x, double y, double z) {
    }

    public static void main(String[] args) throws Exception {
        SharedConstants.getCurrentVersion();
        Bootstrap.bootStrap();
        var registry = RegistryAccess.builtin();
        var feature = StructureFeatures.BASTION_REMNANT;
        var config = StructureSettings.DEFAULTS.get(StructureFeature.BASTION_REMNANT);
        Path jar = Path.of(args[0]);
        Map<String, CompoundTag> templates = new HashMap<>();
        try (var resources = new SimpleReloadableResourceManager(PackType.SERVER_DATA);
             var storage = LevelStorageSource.createDefault(Path.of(args[1])).createAccess("probe");
             var archive = new ZipFile(jar.toFile())) {
            resources.add(new FilePackResources(jar.toFile()));
            var manager = new StructureManager(resources, storage, DataFixers.getDataFixer());
            for (String line : Files.readAllLines(Path.of(args[2]))) {
                if (line.isBlank() || line.startsWith("#")) continue;
                String[] input = line.split("\t");
                long index = Long.parseLong(input[0]);
                long carver = Long.parseLong(input[1]);
                long seed = Long.parseLong(input[2]);
                int blockX = Integer.parseInt(input[3]), blockZ = Integer.parseInt(input[4]);
                ChunkPos chunk = new ChunkPos(blockX >> 4, blockZ >> 4);
                var biomeSource = MultiNoiseBiomeSource.Preset.NETHER.biomeSource(registry.registryOrThrow(Registry.BIOME_REGISTRY), seed);
                var biome = biomeSource.getNoiseBiome(chunk.x * 4 + 2, 0, chunk.z * 4 + 2);
                if (biome.getGenerationSettings().structures().stream().noneMatch(s -> s.get().feature == feature.feature)) {
                    throw new AssertionError("Vanilla biome rejects " + seed + " at " + chunk);
                }
                var start = feature.generate(registry, null, biomeSource, manager, seed, chunk, biome, 0, config);
                if (!start.isValid()) throw new AssertionError("Vanilla start missing for " + seed + " at " + chunk);
                var modeled = BastionRemnantGenerator.generateAtChunk(seed, chunk.x, chunk.z).orElseThrow();
                var pieces = start.createTag(chunk.x, chunk.z).getList("Children", 10);
                if (pieces.size() != modeled.pieces().size()) throw new AssertionError("Piece count mismatch");
                Map<Mob, Integer> actual = new HashMap<>();
                for (int i = 0; i < pieces.size(); ++i) {
                    var piece = pieces.getCompound(i);
                    String location = piece.getCompound("pool_element").getString("location");
                    int x = piece.getInt("PosX"), y = piece.getInt("PosY"), z = piece.getInt("PosZ");
                    Rotation rotation = Rotation.valueOf(piece.getString("rotation"));
                    var expected = modeled.pieces().get(i);
                    if (!location.equals(expected.template()) || x != expected.origin().getX()
                        || y != expected.origin().getY() || z != expected.origin().getZ()
                        || !rotation.name().equals(expected.rotation().name())) {
                        throw new AssertionError("Piece mismatch for " + seed + " at index " + i);
                    }
                    CompoundTag template = templates.get(location);
                    if (template == null) {
                        String path = location.substring(location.indexOf(':') + 1);
                        var entry = archive.getEntry("data/minecraft/structures/" + path + ".nbt");
                        if (entry == null) throw new AssertionError("Missing template " + location);
                        try (var raw = archive.getInputStream(entry)) {
                            template = NbtIo.readCompressed(raw);
                        }
                        templates.put(location, template);
                    }
                    for (var data : template.getList("entities", 10)) {
                        if (!(data instanceof CompoundTag entity)) throw new AssertionError("Invalid entity data");
                        var anchor = entity.getList("blockPos", 3);
                        int worldAnchorY = y + anchor.getInt(1);
                        if (worldAnchorY < 1 || worldAnchorY > 512) continue;
                        var pos = entity.getList("pos", 6);
                        Vec3 transformed = StructureTemplate.transform(
                                new Vec3(pos.getDouble(0), pos.getDouble(1), pos.getDouble(2)),
                                Mirror.NONE, rotation, BlockPos.ZERO).add(x, y, z);
                        var mob = new Mob(entity.getCompound("nbt").getString("id"), transformed.x, transformed.y, transformed.z);
                        actual.merge(mob, 1, Integer::sum);
                    }
                }
                Map<Mob, Integer> expected = new HashMap<>();
                for (var mob : modeled.mobs()) {
                    expected.merge(new Mob(mob.entityId(), mob.x(), mob.y(), mob.z()), 1, Integer::sum);
                }
                if (!actual.equals(expected)) throw new AssertionError("Mob coordinates differ for " + seed);
                int brutes = count(actual, "minecraft:piglin_brute");
                int piglins = count(actual, "minecraft:piglin");
                int hoglins = count(actual, "minecraft:hoglin");
                if (index == -1) {
                    if (!List.of(brutes, piglins, hoglins).equals(List.of(6, 17, 8))) throw new AssertionError("Control failed");
                    System.out.printf("CONTROL\t%d\t%d\t%d\t%d%n", seed, brutes, piglins, hoglins);
                } else {
                    if (brutes == 0 || piglins != 0) throw new AssertionError("False positive for " + seed);
                    System.out.printf("VERIFIED_WORLD\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d\t%d%n",
                            index, carver, seed, blockX, blockZ, pieces.size(), brutes, piglins, hoglins);
                }
            }
        }
    }

    private static int count(Map<Mob, Integer> mobs, String id) {
        return mobs.entrySet().stream().filter(mob -> mob.getKey().id().equals(id))
                .mapToInt(Map.Entry::getValue).sum();
    }
}
