import dev.xpple.cubiomes.*;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

public class DesertPyramidTests {
    private final Arena arena = Arena.global();
    private static final int FAIL = 0;
    private static final int SUCCESS = 1;

    @BeforeAll
    public static void initCubiomes() {
        CubiomesInit.load();
    }

    @Test
    public void testDesertPyramid26_2() {
        int version = Cubiomes.MC_26_2();
        long seed = 1145L;
        int chunkX = -9;
        int chunkZ = 5;
        int blockX = chunkX * 16;
        int blockZ = chunkZ * 16;

        int structure = Cubiomes.Desert_Pyramid();

        MemorySegment saltConfig = StructureSaltConfig.allocate(this.arena);
        assertNotEquals(FAIL, Cubiomes.getStructureSaltConfig(structure, version, -1, saltConfig));

        MemorySegment structureVariant = StructureVariant.allocate(this.arena);
        assertNotEquals(FAIL, Cubiomes.getVariant(structureVariant, structure, version, seed, blockX, blockZ, -1));

        MemorySegment pos = Pos.allocate(arena);
        assertEquals(SUCCESS, Cubiomes.getStructurePos(structure, version, seed, -1, 0, pos));
        assertEquals(blockX, Pos.x(pos));
        assertEquals(blockZ, Pos.z(pos));

        MemorySegment generator = Generator.allocate(arena);
        Cubiomes.setupGenerator(generator, version, 0);
        Cubiomes.applySeed(generator, Cubiomes.DIM_OVERWORLD(), seed);
        assertEquals(SUCCESS, Cubiomes.isViableStructurePos(structure, generator, blockX, blockZ, 0));

        assertEquals(SUCCESS, Cubiomes.isViableStructureTerrain(structure, generator, blockX, blockZ));

        MemorySegment piece = Piece.allocate(this.arena);
        assertEquals(SUCCESS, Cubiomes.getStructurePieces(piece, 0, structure, saltConfig, structureVariant, version, seed, blockX, blockZ));

        MemorySegment lootTable = Piece.lootTables(piece).getAtIndex(ValueLayout.ADDRESS, 0).reinterpret(Long.MAX_VALUE);
        assertEquals("chests/desert_pyramid", lootTable.getString(0));

        MemorySegment lootSeeds = Piece.lootSeeds(piece);
        assertEquals(-2984094728563206831L, lootSeeds.getAtIndex(Cubiomes.C_LONG_LONG, 0));
        assertEquals(5430533840076039592L, lootSeeds.getAtIndex(Cubiomes.C_LONG_LONG, 1));
        assertEquals(-3924189669183785966L, lootSeeds.getAtIndex(Cubiomes.C_LONG_LONG, 2));
        assertEquals(1448039485150986295L, lootSeeds.getAtIndex(Cubiomes.C_LONG_LONG, 3));

        MemorySegment ltcPtr = this.arena.allocate(Cubiomes.C_POINTER);
        assertNotEquals(FAIL, Cubiomes.init_loot_table_name(ltcPtr, lootTable, version));
        MemorySegment ltc = ltcPtr.get(ValueLayout.ADDRESS, 0).reinterpret(LootTableContext.sizeof());
        Cubiomes.set_loot_seed(ltc, 1448039485150986295L);
        Cubiomes.generate_loot(ltc);

        int sand = 0;
        int string = 0;
        int emerald = 0;
        int gold = 0;
        int bone = 0;

        int lootSize = LootTableContext.generated_item_count(ltc);
        MemorySegment lootArray = LootTableContext.generated_items(ltc);
        for (int lootIdx = 0; lootIdx < lootSize; lootIdx++) {
            MemorySegment itemStack = ItemStack.asSlice(lootArray, lootIdx);
            int itemId = Cubiomes.get_global_item_id(ltc, ItemStack.item(itemStack));
            int count = ItemStack.count(itemStack);
            if (itemId == Cubiomes.ITEM_SAND()) sand += count;
            if (itemId == Cubiomes.ITEM_STRING()) string += count;
            if (itemId == Cubiomes.ITEM_EMERALD()) emerald += count;
            if (itemId == Cubiomes.ITEM_GOLD_INGOT()) gold += count;
            if (itemId == Cubiomes.ITEM_BONE()) bone += count;
        }

        assertEquals(5, sand);
        assertEquals(2, string);
        assertEquals(2, emerald);
        assertEquals(2, gold);
        assertEquals(9, bone);
    }
}
