#pragma once

#if defined(__CUDACC__) || defined(__CUDACC_RTC__)
#define BRG_HD __host__ __device__
#else
#define BRG_HD
#endif

namespace prefix {

using u8 = unsigned char;
using s8 = signed char;
using u16 = unsigned short;
using u32 = unsigned int;
using u64 = unsigned long long;

constexpr int models = 64;
constexpr int pools = 24;
constexpr int connectors = 1024;
constexpr int signatures = 128;
constexpr int variants = 4 * models;
constexpr int maxShuffle = 16;
constexpr int maxPieces = 24;
constexpr u8 none = 255;
constexpr u64 lcgMask = (1ULL << 48) - 1;
constexpr u64 lcgA = 0x5DEECE66DULL;
constexpr u64 lcgInverse = 0xDFE05BCB1365ULL;
constexpr u64 seedRange = 1ULL << 46;

struct Position {
    int x, y, z;

    BRG_HD Position operator+(Position p) const { return {x + p.x, y + p.y, z + p.z}; }
    BRG_HD Position operator-(Position p) const { return {x - p.x, y - p.y, z - p.z}; }
};

struct Local {
    s8 x, y, z;

    BRG_HD Position unpack() const { return {x, y, z}; }
    BRG_HD static Local pack(Position p) { return {s8(p.x), s8(p.y), s8(p.z)}; }
};

struct Box {
    Local low, high;

    BRG_HD bool contains(Position p) const {
        return p.x >= low.x && p.x <= high.x && p.y >= low.y && p.y <= high.y && p.z >= low.z && p.z <= high.z;
    }

    BRG_HD bool contains(Box b) const { return contains(b.low.unpack()) && contains(b.high.unpack()); }

    BRG_HD bool intersects(Box b) const {
        return low.x <= b.high.x && b.low.x <= high.x && low.y <= b.high.y && b.low.y <= high.y
               && low.z <= b.high.z && b.low.z <= high.z;
    }
};

struct Jigsaw {
    Local offset;
    u8 pool, direction, signature, target, name;
};

struct Variant {
    Box box;
    u16 first;
    u8 count;
    u8 flags;
    s8 mobY;
};

constexpr u8 piglin = 1;
constexpr u8 brute = 2;
constexpr u8 avoidShape = 4;

struct Pool {
    u8 items[maxShuffle];
    u8 count;
    bool piglinPool;
};

struct Tables {
    u32 cutoff[maxShuffle + 1];
    u32 reciprocal[maxShuffle + 1];
    Pool pool[pools];
    Variant variant[variants];
    Jigsaw connector[connectors];
    u16 match[signatures][variants];
    u8 rootModel;
};

BRG_HD inline u64 secondState(u64 index) {
    constexpr u64 mask = seedRange - 1;
    u64 v = index & mask;
    v = ((v ^ (v >> 23)) * 0xBF58476D1CE4E5B9ULL) & mask;
    v = ((v ^ (v >> 21)) * 0x94D049BB133111EBULL) & mask;
    return seedRange | (v ^ (v >> 24));
}

BRG_HD inline u64 carverSeed(u64 second) {
    u64 first = (second - 11) * lcgInverse & lcgMask;
    return (((first - 11) * lcgInverse) & lcgMask) ^ lcgA;
}

struct Random {
    u64 state;
    const Tables& tables;

    BRG_HD u32 roll() {
        state = (state * lcgA + 11) & lcgMask;
        return u32(state >> 17);
    }

    BRG_HD u32 accepted(int bound) {
        u32 value = roll();
        while (value >= tables.cutoff[bound]) value = roll();
        return value;
    }

    BRG_HD int next(int bound) {
        u32 value = accepted(bound);
        if ((bound & (bound - 1)) == 0) return int((u64(value) * bound) >> 31);
#ifdef __CUDA_ARCH__
        u32 quotient = __umulhi(value, tables.reciprocal[bound]);
#else
        u32 quotient = u32((u64(value) * tables.reciprocal[bound]) >> 32);
#endif
        u32 remainder = value - quotient * bound;
        return int(remainder >= u32(bound) ? remainder - bound : remainder);
    }

    BRG_HD void skipRotationShuffle() {
        roll();
        accepted(3);
        roll();
    }

    BRG_HD void skipJigsawShuffle(int n) {
        for (int bound = n; bound > 2; --bound) accepted(bound);
        if (n >= 2) roll();
    }
};

// Stable pools have at most 15 entries and at most 10 jigsaws per rotation.
BRG_HD inline u64 swapNibbles(u64 order, int a, int b) {
    int shiftA = a * 4, shiftB = b * 4;
    u64 different = ((order >> shiftA) ^ (order >> shiftB)) & 15;
    return order ^ ((different << shiftA) | (different << shiftB));
}

BRG_HD inline u64 shuffle(int count, bool pool, Random& random) {
    u64 order = 0xFEDCBA9876543210ULL;
    for (int bound = count; bound >= 2; --bound) {
        order = swapNibbles(order, bound - 1, random.next(bound));
    }
    if (pool) random.roll();
    return order;
}

BRG_HD inline Position offset(int direction) {
    switch (direction) {
        case 0: return {0,1,0};
        case 1: return {0,-1,0};
        case 2: return {0,0,-1};
        case 3: return {1,0,0};
        case 4: return {0,0,1};
        default: return {-1,0,0};
    }
}

struct Node {
    Box box;
    Local origin;
    u16 variant;
    u8 space, depth, previous = none;
};

enum Outcome { Reject, Continue, Match };

struct Result {
    Outcome outcome;
    int pieces;
};

template<int Limit>
struct Board {
    static_assert(Limit <= maxPieces, "Use the complete generator after the prefix");
    Node nodes[Limit];
    u8 head[Limit + 1];
    Box outside;
    int size = 0;

    BRG_HD bool fits(Position low, Position high, int space, Box& box) const {
        Box bounds = space == 0 ? outside : nodes[space - 1].box;
        if (!bounds.contains(low) || !bounds.contains(high)) return false;
        box = {Local::pack(low), Local::pack(high)};
        for (u8 i = head[space]; i != none; i = nodes[i].previous) {
            if (nodes[i].box.intersects(box)) return false;
        }
        return true;
    }

    BRG_HD void place(Node node) {
        node.previous = head[node.space];
        head[node.space] = u8(size);
        nodes[size++] = node;
        head[size] = none;
    }

    BRG_HD bool tryVariant(Node& child, const Variant& variant, int connector,
                           Position attachment, int space, const Tables& tables) const {
        Position origin = attachment - tables.connector[variant.first + connector].offset.unpack();
        if (!fits(origin + variant.box.low.unpack(), origin + variant.box.high.unpack(), space, child.box)) return false;
        child.origin = Local::pack(origin);
        return true;
    }

    BRG_HD bool findMob(Node& child, Jigsaw parent, Position attachment, int space, const Pool& pool,
                        u64 order, Random& random) const {
        Box shortBox;
        bool shortFits = parent.direction == 0 && fits(attachment, attachment, space, shortBox);
        Box tallBox;
        bool tallFits = shortFits && fits(attachment, attachment + Position{0,2,0}, space, tallBox);
        for (int i = 0; i < pool.count; ++i, order >>= 4) {
            int id = pool.items[order & 15] * 4;
            const Variant& model = random.tables.variant[id];
            random.skipRotationShuffle();
            bool tall = model.box.high.y == 2;
            if ((tall ? tallFits : shortFits) && parent.target == random.tables.connector[model.first].name) {
                // The rotations share this box. Its sole jigsaw leads to the empty pool.
                child = {tall ? tallBox : shortBox, Local::pack(attachment), u16(id), u8(space), 0, none};
                return true;
            }
        }
        return false;
    }

    BRG_HD bool findChild(Node& child, Jigsaw parent, Position attachment, int space, Random& random) const {
        const Pool& pool = random.tables.pool[parent.pool];
        u64 order = shuffle(pool.count, true, random);
        if (pool.piglinPool) return findMob(child, parent, attachment, space, pool, order, random);
        for (int i = 0; i < pool.count; ++i, order >>= 4) {
            int id = pool.items[order & 15] * 4;
            u64 rotations = shuffle(4, false, random);
            for (int r = 0; r < 4; ++r, rotations >>= 4) {
                int vid = id + int(rotations & 15);
                const Variant& variant = random.tables.variant[vid];
                unsigned matching = random.tables.match[parent.signature][vid];
                if ((matching & (matching - 1)) == 0) {
                    random.skipJigsawShuffle(variant.count);
                    if (!matching) continue;
#ifdef __CUDA_ARCH__
                    int index = __ffs(int(matching)) - 1;
#else
                    int index = 0;
                    for (; (matching & (1U << index)) == 0; ++index) {}
#endif
                    if (!tryVariant(child, variant, index, attachment, space, random.tables)) continue;
                    child.variant = u16(vid);
                    return true;
                }
                u64 choices = shuffle(variant.count, false, random);
                for (int j = 0; j < variant.count; ++j, choices >>= 4) {
                    int index = int(choices & 15);
                    if (!(matching & (1U << index))) continue;
                    if (!tryVariant(child, variant, index, attachment, space, random.tables)) continue;
                    child.variant = u16(vid);
                    return true;
                }
            }
        }
        return false;
    }

    BRG_HD Result run(const Tables& tables, u64 second, int blockX, int blockZ, bool priority) {
        int rotation = int(((second - 11) * lcgInverse & lcgMask) >> 46);
        u16 vid = u16(tables.rootModel * 4 + rotation);
        auto model = tables.variant[vid];
        Position origin{0,32,0};
        Position low = origin + model.box.low.unpack(), high = origin + model.box.high.unpack();
        // The original midpoint division rounds toward zero in world coordinates.
        int x = (blockX + blockX + low.x + high.x) / 2 - blockX;
        int z = (blockZ + blockZ + low.z + high.z) / 2 - blockZ;
        outside = {{s8(x - 80), -47, s8(z - 80)}, {s8(x + 80), 113, s8(z + 80)}};
        head[0] = none;
        place({{Local::pack(low), Local::pack(high)}, Local::pack(origin), vid, 0, 0, none});
        Random random{second, tables};
        bool hasBrute = false;
        for (int index = 0; index < size; ++index) {
            Node parent = nodes[index];
            if (parent.depth >= 6) continue;
            const Variant& variant = tables.variant[parent.variant];
            u64 order = shuffle(variant.count, false, random);
            for (int i = 0; i < variant.count; ++i, order >>= 4) {
                const Jigsaw& joint = tables.connector[variant.first + (order & 15)];
                if (tables.pool[joint.pool].count == 0) continue;
                Position attachment = parent.origin.unpack() + joint.offset.unpack() + offset(joint.direction);
                int space = parent.box.contains(attachment) ? index + 1 : parent.space;
                Node child;
                if (!findChild(child, joint, attachment, space, random)) continue;
                const Variant& chosen = tables.variant[child.variant];
                if (priority && (chosen.flags & avoidShape)) return {Reject, size + 1};
                int y = child.origin.y + chosen.mobY;
                if (y >= 1 && y <= 512) {
                    if (chosen.flags & piglin) return {Reject, size + 1};
                    hasBrute |= (chosen.flags & brute) != 0;
                }
                if (size + 1 == Limit) return {Continue, Limit};
                child.depth = parent.depth + 1;
                child.space = u8(space);
                place(child);
            }
        }
        return {hasBrute ? Match : Reject, size};
    }
};

} // namespace prefix
