import com.github.debris.brg.BastionRemnantGenerator;
import com.github.debris.brg.BastionRemnantGenerator.Bounds;

class BastionProbe {
    public static void main(String[] args) {
        long seed = Long.parseLong(args[0]);
        int x = Integer.parseInt(args[1]);
        int z = Integer.parseInt(args[2]);
        var bastion = args.length == 4 ? BastionRemnantGenerator.generateLayout(seed, x >> 4, z >> 4)
                : BastionRemnantGenerator.generate(seed, x, z).orElseThrow();
        System.out.println("bounds\t" + box(bastion.bounds()));
        for (var piece : bastion.pieces()) {
            var pos = piece.origin();
            System.out.printf("piece\t%s\t%d\t%d\t%d\t%s\t%d\t%s%n",
                    piece.template(), pos.getX(), pos.getY(), pos.getZ(), piece.rotation().name(),
                    piece.groundLevelDelta(), box(piece.bounds()));
            for (var junction : piece.junctions()) {
                System.out.printf("junction\t%d\t%d\t%d\t%d%n", junction.sourceX(), junction.sourceGroundY(),
                        junction.sourceZ(), junction.deltaY());
            }
        }
        for (var mob : bastion.mobs()) {
            System.out.printf("mob\t%s\t%s\t%s\t%s\t%s\t%s\t%d\t%d\t%s%n",
                    mob.entityId(), mob.x(), mob.y(), mob.z(), mob.yaw(), mob.pitch(), mob.persistent() ? 1 : 0,
                    mob.cannotBeHunted() ? 1 : 0, mob.mainHand());
        }
    }

    static String box(Bounds box) {
        return "%d\t%d\t%d\t%d\t%d\t%d".formatted(box.minX(), box.minY(), box.minZ(),
                box.maxX(), box.maxY(), box.maxZ());
    }
}
