package com.github.debris.brg;

import com.seedfinding.mcbiome.source.NetherBiomeSource;
import com.seedfinding.mccore.rand.ChunkRand;
import com.seedfinding.mccore.util.block.BlockBox;
import com.seedfinding.mccore.util.block.BlockDirection;
import com.seedfinding.mccore.util.block.BlockMirror;
import com.seedfinding.mccore.util.block.BlockRotation;
import com.seedfinding.mccore.util.pos.BPos;
import com.seedfinding.mccore.util.pos.CPos;
import com.seedfinding.mccore.version.MCVersion;
import com.seedfinding.mcfeature.structure.BastionRemnant;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Vanilla Java Edition 1.16.5 bastion layout and initial template mob spawns. */
public final class BastionRemnantGenerator {
    private static final MCVersion VERSION = MCVersion.v1_16_5;
    private static final BastionRemnant FEATURE = new BastionRemnant(VERSION);
    private static final int GROUND_Y = 33;
    private static final int MAX_DEPTH = 6;
    private static final int MAX_DISTANCE = 80;
    private static final int START_BOX_PADDING = 12;
    private static final String START_POOL = "minecraft:bastion/starts";
    private static final String EMPTY_POOL = "minecraft:empty";
    private static final String RESOURCE = "/bastion-1.16.5.tsv";
    private static final Map<String, Pool> POOLS = loadPools();

    private BastionRemnantGenerator() {
    }

    /** Checks the Nether start chunk containing these block coordinates and generates its bastion. */
    public static Optional<Bastion> generate(long worldSeed, int blockX, int blockZ) {
        return generateAtChunk(worldSeed, blockX >> 4, blockZ >> 4);
    }

    /** Checks structure spacing, the fortress split, and the Nether biome at the start chunk. */
    public static Optional<Bastion> generateAtChunk(long worldSeed, int chunkX, int chunkZ) {
        int regionX = Math.floorDiv(chunkX, FEATURE.getSpacing());
        int regionZ = Math.floorDiv(chunkZ, FEATURE.getSpacing());
        CPos candidate = FEATURE.getInRegion(worldSeed, regionX, regionZ, new ChunkRand());
        if (candidate == null || candidate.getX() != chunkX || candidate.getZ() != chunkZ) {
            return Optional.empty();
        }
        var biomeSource = new NetherBiomeSource(VERSION, worldSeed);
        if (!FEATURE.isValidBiome(biomeSource.getBiomeForNoiseGen(chunkX * 4 + 2, 0, chunkZ * 4 + 2))) {
            return Optional.empty();
        }
        return Optional.of(generateLayout(worldSeed, chunkX, chunkZ));
    }

    /** Generates a layout at an assumed start chunk using the lower 48 bits of the seed. */
    public static Bastion generateLayout(long structureSeed, int chunkX, int chunkZ) {
        Assembly assembly = assemble(structureSeed, chunkX, chunkZ, true);
        List<PlacedPiece> pieces = assembly.pieces;
        Bounds bounds = pieces.getFirst().bounds;
        List<Piece> result = new ArrayList<>(pieces.size());
        List<MobSpawn> mobs = new ArrayList<>();
        for (PlacedPiece piece : pieces) {
            for (TemplateMob mob : piece.template.mobs) {
                if (mob.isInDecorationHeight(piece.origin)) {
                    mobs.add(mob.place(piece, result.size()));
                }
            }
            result.add(new Piece(piece.template.id, piece.origin, piece.rotation, piece.bounds,
                    GROUND_Y - piece.origin.getY(), piece.junctions));
            bounds = bounds.union(piece.bounds);
        }
        return new Bastion(new CPos(chunkX, chunkZ), bounds.expand(START_BOX_PADDING), result, mobs);
    }

    /**
     * Screens the layout at an assumed start chunk for at least one brute and zero ordinary piglins.
     * Hoglins are allowed. Call {@link #generateAtChunk(long, int, int)} to verify a surviving start.
     */
    public static boolean hasOnlyBrutes(long structureSeed, int chunkX, int chunkZ) {
        Assembly assembly = assemble(structureSeed, chunkX, chunkZ, false);
        return !assembly.hasPiglin && assembly.hasBrute;
    }

    private static Assembly assemble(long structureSeed, int chunkX, int chunkZ, boolean keepLayout) {
        ChunkRand random = new ChunkRand();
        random.setCarverSeed(structureSeed, chunkX, chunkZ, VERSION);

        BlockRotation rotation = BlockRotation.getRandom(random);
        List<Template> starts = POOLS.get(START_POOL).templates;
        Template template = starts.get(random.nextInt(starts.size()));
        BPos origin = new BPos(chunkX << 4, GROUND_Y - 1, chunkZ << 4);
        Bounds rootBounds = template.at(rotation).bounds.offset(origin);
        PlacedPiece root = new PlacedPiece(template, origin, rotation, rootBounds);
        int centerX = (rootBounds.minX + rootBounds.maxX) / 2;
        int centerZ = (rootBounds.minZ + rootBounds.maxZ) / 2;
        Bounds limits = new Bounds(
                centerX - MAX_DISTANCE, GROUND_Y - MAX_DISTANCE, centerZ - MAX_DISTANCE,
                centerX + MAX_DISTANCE, GROUND_Y + MAX_DISTANCE, centerZ + MAX_DISTANCE);
        FreeSpace exterior = new FreeSpace(limits);
        exterior.occupied.add(rootBounds);

        Assembly assembly = new Assembly(keepLayout);
        assembly.accept(root);
        Deque<PendingPiece> pending = new ArrayDeque<>();
        pending.addLast(new PendingPiece(root, exterior, 0));
        while (!pending.isEmpty() && !assembly.hasPiglin) {
            placeChildren(pending.removeFirst(), random, assembly, pending);
        }
        return assembly;
    }

    private static void placeChildren(PendingPiece state, ChunkRand random, Assembly assembly,
                                      Deque<PendingPiece> pending) {
        PlacedPiece parent = state.piece;
        FreeSpace interior = new FreeSpace(parent.bounds);
        List<Jigsaw> jigsaws = new ArrayList<>(parent.template.at(parent.rotation).jigsaws);
        random.shuffle(jigsaws);
        for (Jigsaw jigsaw : jigsaws) {
            Pool pool = POOLS.get(jigsaw.pool);
            if (pool == null || (pool.templates.isEmpty() && !jigsaw.pool.equals(EMPTY_POOL))) {
                continue;
            }
            Pool fallback = POOLS.get(pool.fallback);
            if (fallback == null || (fallback.templates.isEmpty() && !pool.fallback.equals(EMPTY_POOL))) {
                continue;
            }

            BPos parentConnector = parent.origin.add(jigsaw.pos);
            BPos attachment = parentConnector.relative(jigsaw.front);
            FreeSpace space = parent.bounds.contains(attachment) ? interior : state.space;
            List<Template> candidates = new ArrayList<>();
            if (state.depth < MAX_DEPTH) {
                addShuffledTemplates(candidates, pool, random);
            }
            addShuffledTemplates(candidates, fallback, random);
            PlacedPiece child = findChild(jigsaw, attachment, space, candidates, random);
            if (child == null) {
                continue;
            }

            if (!assembly.accept(child)) {
                return;
            }
            space.occupied.add(child.bounds);
            if (assembly.keepLayout) {
                int deltaY = child.origin.getY() - parent.origin.getY();
                parent.junctions.add(new Junction(attachment.getX(), GROUND_Y, attachment.getZ(), deltaY));
                int childSourceGroundY = GROUND_Y + parentConnector.getY() - attachment.getY();
                child.junctions.add(new Junction(parentConnector.getX(), childSourceGroundY, parentConnector.getZ(), -deltaY));
            }
            if (state.depth < MAX_DEPTH) {
                pending.addLast(new PendingPiece(child, space, state.depth + 1));
            }
        }
    }

    private static void addShuffledTemplates(List<Template> destination, Pool pool, ChunkRand random) {
        List<Template> shuffled = new ArrayList<>(pool.templates);
        // Minecraft 1.16.5 uses fastutil ObjectArrays.shuffle for pools, including nextInt(1).
        for (int size = shuffled.size(); size > 0; size--) {
            Collections.swap(shuffled, size - 1, random.nextInt(size));
        }
        destination.addAll(shuffled);
    }

    private static PlacedPiece findChild(Jigsaw parent, BPos attachment, FreeSpace space,
                                         List<Template> candidates, ChunkRand random) {
        for (Template template : candidates) {
            for (BlockRotation rotation : BlockRotation.getShuffled(random)) {
                RotatedTemplate rotated = template.at(rotation);
                List<Jigsaw> jigsaws = new ArrayList<>(rotated.jigsaws);
                random.shuffle(jigsaws);
                for (Jigsaw child : jigsaws) {
                    if (!parent.canAttach(child)) {
                        continue;
                    }
                    BPos origin = attachment.subtract(child.pos);
                    Bounds bounds = rotated.bounds.offset(origin);
                    if (space.fits(bounds)) {
                        return new PlacedPiece(template, origin, rotation, bounds);
                    }
                }
            }
        }
        return null;
    }

    /** Pieces retain vanilla placement order. Bounds include the start's terrain-adaptation padding. */
    public record Bastion(CPos startChunk, Bounds bounds, List<Piece> pieces, List<MobSpawn> mobs) {
        public Bastion {
            pieces = List.copyOf(pieces);
            mobs = List.copyOf(mobs);
        }
    }

    public record Piece(String template, BPos origin, BlockRotation rotation, Bounds bounds,
                        int groundLevelDelta, List<Junction> junctions) {
        public Piece {
            junctions = List.copyOf(junctions);
        }
    }

    public record Junction(int sourceX, int sourceGroundY, int sourceZ, int deltaY) {
    }

    /**
     * World-space spawn as placed by the template. The piece index refers to {@link Bastion#pieces()}.
     * The anchor controls which chunk places the entity. Main hand is the deterministic item ID
     * (minecraft:air for an empty hand). Age, armor, and enchantments can depend on the live level RNG.
     */
    public record MobSpawn(int pieceIndex, String entityId, BPos anchor, double x, double y, double z,
                           float yaw, float pitch, boolean persistent, boolean cannotBeHunted, String mainHand) {
    }

    /** Inclusive block coordinates. */
    public record Bounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        private Bounds offset(BPos pos) {
            return new Bounds(minX + pos.getX(), minY + pos.getY(), minZ + pos.getZ(),
                    maxX + pos.getX(), maxY + pos.getY(), maxZ + pos.getZ());
        }

        private Bounds union(Bounds other) {
            return new Bounds(Math.min(minX, other.minX), Math.min(minY, other.minY), Math.min(minZ, other.minZ),
                    Math.max(maxX, other.maxX), Math.max(maxY, other.maxY), Math.max(maxZ, other.maxZ));
        }

        private Bounds expand(int padding) {
            return new Bounds(minX - padding, minY - padding, minZ - padding,
                    maxX + padding, maxY + padding, maxZ + padding);
        }

        public boolean contains(BPos pos) {
            return pos.getX() >= minX && pos.getX() <= maxX
                    && pos.getY() >= minY && pos.getY() <= maxY
                    && pos.getZ() >= minZ && pos.getZ() <= maxZ;
        }

        private boolean contains(Bounds other) {
            return minX <= other.minX && minY <= other.minY && minZ <= other.minZ
                    && maxX >= other.maxX && maxY >= other.maxY && maxZ >= other.maxZ;
        }

        private boolean intersects(Bounds other) {
            return minX <= other.maxX && maxX >= other.minX && minY <= other.maxY && maxY >= other.minY
                    && minZ <= other.maxZ && maxZ >= other.minZ;
        }
    }

    private record Jigsaw(BPos pos, BlockDirection front, BlockDirection top, String pool,
                          String name, String target, boolean rollable) {
        private boolean canAttach(Jigsaw child) {
            BlockDirection opposite = switch (child.front) {
                case UP -> BlockDirection.DOWN;
                case DOWN -> BlockDirection.UP;
                default -> child.front.getOpposite();
            };
            return front == opposite && (rollable || top == child.top) && target.equals(child.name);
        }

        private Jigsaw rotate(BlockRotation rotation) {
            return new Jigsaw(rotation.rotate(pos, BPos.ORIGIN), rotation.rotate(front), rotation.rotate(top),
                    pool, name, target, rollable);
        }
    }

    private record TemplateMob(String id, BPos anchor, double x, double y, double z, float yaw, float pitch,
                               boolean persistent, boolean cannotBeHunted, String mainHand) {
        private boolean isInDecorationHeight(BPos origin) {
            int anchorY = origin.getY() + anchor.getY();
            return anchorY >= 1 && anchorY <= 512;
        }

        private MobSpawn place(PlacedPiece piece, int pieceIndex) {
            BPos transformedAnchor = piece.rotation.rotate(anchor, BPos.ORIGIN).add(piece.origin);
            // StructureTemplate rotates precise positions about the center of the origin block.
            double rotatedX = switch (piece.rotation) {
                case NONE -> x;
                case CLOCKWISE_90 -> 1.0 - z;
                case CLOCKWISE_180 -> 1.0 - x;
                case COUNTERCLOCKWISE_90 -> z;
            };
            double rotatedZ = switch (piece.rotation) {
                case NONE -> z;
                case CLOCKWISE_90 -> x;
                case CLOCKWISE_180 -> 1.0 - z;
                case COUNTERCLOCKWISE_90 -> 1.0 - x;
            };
            float rotatedYaw = (yaw - 90.0F * piece.rotation.ordinal()) % 360.0F;
            return new MobSpawn(pieceIndex, id, transformedAnchor, rotatedX + piece.origin.getX(),
                    y + piece.origin.getY(), rotatedZ + piece.origin.getZ(), rotatedYaw, pitch,
                    persistent, cannotBeHunted, mainHand);
        }
    }

    private record Pool(String fallback, List<Template> templates) {
    }

    private record RotatedTemplate(Bounds bounds, List<Jigsaw> jigsaws) {
    }

    private record Template(String id, RotatedTemplate[] rotations, List<TemplateMob> mobs) {
        private RotatedTemplate at(BlockRotation rotation) {
            return rotations[rotation.ordinal()];
        }
    }

    private record PlacedPiece(Template template, BPos origin, BlockRotation rotation, Bounds bounds,
                               List<Junction> junctions) {
        private PlacedPiece(Template template, BPos origin, BlockRotation rotation, Bounds bounds) {
            this(template, origin, rotation, bounds, new ArrayList<>());
        }
    }

    private record PendingPiece(PlacedPiece piece, FreeSpace space, int depth) {
    }

    private static final class Assembly {
        private final boolean keepLayout;
        private final List<PlacedPiece> pieces;
        private boolean hasPiglin;
        private boolean hasBrute;

        private Assembly(boolean keepLayout) {
            this.keepLayout = keepLayout;
            this.pieces = keepLayout ? new ArrayList<>() : List.of();
        }

        private boolean accept(PlacedPiece piece) {
            if (keepLayout) {
                pieces.add(piece);
                return true;
            }
            for (TemplateMob mob : piece.template.mobs) {
                if (!mob.isInDecorationHeight(piece.origin)) {
                    continue;
                }
                if (mob.id.equals("minecraft:piglin")) {
                    hasPiglin = true;
                    return false;
                }
                hasBrute |= mob.id.equals("minecraft:piglin_brute");
            }
            return true;
        }
    }

    private static final class FreeSpace {
        private final Bounds limits;
        private final List<Bounds> occupied = new ArrayList<>();

        private FreeSpace(Bounds limits) {
            this.limits = limits;
        }

        private boolean fits(Bounds candidate) {
            // All faces lie on block boundaries, so the vanilla 0.25-block inset gives these same tests.
            if (!limits.contains(candidate)) {
                return false;
            }
            for (Bounds bounds : occupied) {
                if (bounds.intersects(candidate)) {
                    return false;
                }
            }
            return true;
        }
    }

    private static final class TemplateBuilder {
        private final String id;
        private final BPos size;
        private final List<Jigsaw> jigsaws = new ArrayList<>();
        private final List<TemplateMob> mobs = new ArrayList<>();

        private TemplateBuilder(String[] row) {
            id = row[1];
            size = position(row, 2);
        }

        private Template build() {
            BlockRotation[] rotations = BlockRotation.values();
            RotatedTemplate[] rotated = new RotatedTemplate[rotations.length];
            for (BlockRotation rotation : rotations) {
                BlockBox box = BlockBox.getBoundingBox(BPos.ORIGIN, rotation, BPos.ORIGIN, BlockMirror.NONE, size);
                Bounds bounds = new Bounds(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
                rotated[rotation.ordinal()] = new RotatedTemplate(bounds, jigsaws.stream().map(j -> j.rotate(rotation)).toList());
            }
            return new Template(id, rotated, List.copyOf(mobs));
        }
    }

    private static Map<String, Pool> loadPools() {
        var input = BastionRemnantGenerator.class.getResourceAsStream(RESOURCE);
        if (input == null) {
            throw new IllegalStateException("Missing bastion template data: " + RESOURCE);
        }
        List<String[]> poolRows = new ArrayList<>();
        List<TemplateBuilder> templateBuilders = new ArrayList<>();
        try (var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
            TemplateBuilder template = null;
            for (String line; (line = reader.readLine()) != null; ) {
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                String[] row = line.split("\t");
                switch (row[0]) {
                    case "pool" -> poolRows.add(row);
                    case "template" -> {
                        template = new TemplateBuilder(row);
                        templateBuilders.add(template);
                    }
                    case "jigsaw" -> template.jigsaws.add(new Jigsaw(position(row, 1), BlockDirection.valueOf(row[4]),
                            BlockDirection.valueOf(row[5]), row[6], row[7], row[8], row[9].equals("1")));
                    case "mob" -> template.mobs.add(new TemplateMob(row[1], position(row, 2),
                            Double.parseDouble(row[5]), Double.parseDouble(row[6]), Double.parseDouble(row[7]),
                            Float.parseFloat(row[8]), Float.parseFloat(row[9]), row[10].equals("1"), row[11].equals("1"), row[12]));
                    default -> throw new IllegalStateException("Unknown bastion template row type: " + row[0]);
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to read bastion template data", e);
        }

        Map<String, Template> templates = new HashMap<>();
        for (TemplateBuilder builder : templateBuilders) {
            templates.put(builder.id, builder.build());
        }
        Map<String, Pool> pools = new HashMap<>();
        for (String[] row : poolRows) {
            List<Template> weighted = new ArrayList<>();
            for (int i = 3; i < row.length; i += 2) {
                Template template = templates.get(row[i]);
                if (template == null) {
                    throw new IllegalStateException("Unknown bastion template: " + row[i]);
                }
                weighted.addAll(Collections.nCopies(Integer.parseInt(row[i + 1]), template));
            }
            pools.put(row[1], new Pool(row[2], List.copyOf(weighted)));
        }
        return Map.copyOf(pools);
    }

    private static BPos position(String[] row, int offset) {
        return new BPos(Integer.parseInt(row[offset]), Integer.parseInt(row[offset + 1]), Integer.parseInt(row[offset + 2]));
    }
}
