package com.github.debris.brg;

import com.seedfinding.mccore.util.block.BlockRotation;
import com.seedfinding.mccore.util.pos.BPos;
import com.seedfinding.mccore.util.pos.CPos;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BastionRemnantGeneratorTest {
    @Test
    void matchesFrozenSeed999Bastion() {
        var bastion = BastionRemnantGenerator.generate(999, 256, 192).orElseThrow();
        assertEquals(new CPos(16, 12), bastion.startChunk());
        assertEquals(new BastionRemnantGenerator.Bounds(226, 19, 180, 297, 87, 251), bastion.bounds());
        assertEquals(88, bastion.pieces().size());
        assertEquals(174, bastion.pieces().stream().mapToInt(piece -> piece.junctions().size()).sum());
        assertEquals("minecraft:bastion/hoglin_stable/air_base", bastion.pieces().getFirst().template());
        assertEquals(new BPos(256, 32, 192), bastion.pieces().getFirst().origin());
        assertEquals(BlockRotation.NONE, bastion.pieces().getFirst().rotation());

        var mobsById = bastion.mobs().stream().collect(Collectors.groupingBy(BastionRemnantGenerator.MobSpawn::entityId,
                Collectors.counting()));
        assertEquals(Map.of("minecraft:piglin", 17L, "minecraft:piglin_brute", 6L, "minecraft:hoglin", 8L), mobsById);
        assertTrue(bastion.mobs().stream().allMatch(BastionRemnantGenerator.MobSpawn::persistent));
        var brute = bastion.mobs().stream()
                .filter(mob -> mob.entityId().equals("minecraft:piglin_brute") && mob.yaw() == -270.0F)
                .findFirst().orElseThrow();
        assertEquals(new BPos(247, 59, 215), brute.anchor());
        assertEquals(247.51012831044397, brute.x());
        assertEquals(59.0, brute.y());
        assertEquals(215.5111668460572, brute.z());
        assertEquals("minecraft:golden_axe", brute.mainHand());
    }

    @Test
    void rejectsNeighboringChunk() {
        assertTrue(BastionRemnantGenerator.generate(999, 240, 192).isEmpty());
    }

    @Test
    void allBruteFilterRejectsOrdinaryPiglins() {
        assertFalse(BastionRemnantGenerator.hasOnlyBrutes(999, 16, 12));
    }
}
