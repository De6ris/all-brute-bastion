#include <algorithm>
#include <array>
#include <chrono>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <mutex>
#include <sstream>
#include <stdexcept>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

constexpr uint64_t mask48 = (1ULL << 48) - 1;
constexpr uint64_t multiplier = 0x5DEECE66D;
constexpr uint64_t inverseMultiplier = 0xDFE05BCB1365;
constexpr int maxDepth = 6;
constexpr int groundY = 33;
constexpr int maxConnectors = 64;
constexpr int maxPoolSize = 64;

struct Rng {
    uint64_t state;
    bool independent;

    explicit Rng(uint64_t seed, bool independent = false)
        : state(independent ? seed : (seed ^ multiplier) & mask48), independent(independent) {}

    uint32_t bits(int n) {
        if (independent) {
            uint64_t value = (state += 0x9E3779B97F4A7C15ULL);
            value = (value ^ (value >> 30)) * 0xBF58476D1CE4E5B9ULL;
            value = (value ^ (value >> 27)) * 0x94D049BB133111EBULL;
            return (value ^ (value >> 31)) >> (64 - n);
        }
        state = (state * multiplier + 11) & mask48;
        return state >> (48 - n);
    }

    uint64_t nextLong() {
        uint64_t high = uint64_t(bits(32)) << 32;
        uint32_t low = bits(32);
        return high + low - (low & 0x80000000U ? 1ULL << 32 : 0);
    }

    int nextInt(unsigned bound) {
        uint32_t roll = bits(31);
        if ((bound & (bound - 1)) == 0) {
            return (uint64_t(bound) * roll) >> 31;
        }
        uint32_t value = roll % bound;
        while (roll - value + (bound - 1) >= (1U << 31)) {
            roll = bits(31);
            value = roll % bound;
        }
        return value;
    }
};

struct Pos {
    int x, y, z;
    Pos operator+(Pos p) const { return {x + p.x, y + p.y, z + p.z}; }
    Pos operator-(Pos p) const { return {x - p.x, y - p.y, z - p.z}; }
};

struct Box {
    Pos lo, hi;
    Box moved(Pos p) const { return {lo + p, hi + p}; }
    bool contains(Pos p) const {
        return p.x >= lo.x && p.x <= hi.x && p.y >= lo.y && p.y <= hi.y && p.z >= lo.z && p.z <= hi.z;
    }
    bool includes(Box b) const { return contains(b.lo) && contains(b.hi); }
    bool overlaps(Box b) const {
        return lo.x <= b.hi.x && b.lo.x <= hi.x && lo.y <= b.hi.y && b.lo.y <= hi.y
            && lo.z <= b.hi.z && b.lo.z <= hi.z;
    }
};

constexpr Pos directions[] = {{0,1,0}, {0,-1,0}, {0,0,-1}, {1,0,0}, {0,0,1}, {-1,0,0}};
constexpr int opposites[] = {1, 0, 4, 5, 2, 3};

Pos rotate(Pos p, int rotation) {
    switch (rotation) {
        case 1: return {-p.z, p.y, p.x};
        case 2: return {-p.x, p.y, -p.z};
        case 3: return {p.z, p.y, -p.x};
        default: return p;
    }
}

int rotateDirection(int direction, int rotation) {
    return direction < 2 ? direction : 2 + ((direction - 2 + rotation) & 3);
}

struct Connector {
    Pos pos;
    int front, top, pool, name, target;
    bool rollable;

    bool attaches(const Connector& child) const {
        return target == child.name && front == opposites[child.front] && (rollable || top == child.top);
    }
};

struct RotatedTemplate {
    Box box;
    std::vector<Connector> connectors;
};

enum class Mob { None, Piglin, Brute };

struct Template {
    std::string name;
    std::array<RotatedTemplate, 4> rotations;
    Mob mob = Mob::None;
    int mobY = 0;
    bool tripleTower = false;
    bool widerWall = false;
};

struct Pool {
    std::vector<int> weighted;
    bool hasPiglin = false;
};

struct Data {
    std::vector<Template> templates;
    std::vector<Pool> pools;
    int start;

    explicit Data(const std::string& path) {
        std::unordered_map<std::string, int> templateIds, poolIds, connectorNames;
        std::vector<std::vector<std::string>> rows;
        std::ifstream file(path);
        if (!file) throw std::runtime_error("Unable to open template data");
        for (std::string line; std::getline(file, line); ) {
            if (line.empty() || line.front() == '#') continue;
            if (line.back() == '\r') line.pop_back();
            std::istringstream stream(line);
            std::vector<std::string> row;
            for (std::string word; std::getline(stream, word, '\t'); ) row.push_back(word);
            rows.push_back(std::move(row));
        }

        auto id = [](auto& ids, const std::string& name) { return ids.try_emplace(name, ids.size()).first->second; };
        auto pos = [](const auto& row, int i) { return Pos{std::stoi(row[i]), std::stoi(row[i+1]), std::stoi(row[i+2])}; };
        const std::unordered_map<std::string, int> directionIds{
            {"UP",0}, {"DOWN",1}, {"NORTH",2}, {"EAST",3}, {"SOUTH",4}, {"WEST",5}};

        for (const auto& row : rows) {
            if (row[0] == "pool") id(poolIds, row[1]);
            if (row[0] == "jigsaw") id(poolIds, row[6]);
        }
        pools.resize(poolIds.size());
        start = poolIds.at("minecraft:bastion/starts");
        for (const auto& row : rows) {
            if (row[0] == "template") {
                id(templateIds, row[1]);
                Pos span = pos(row, 2) - Pos{1,1,1};
                auto& model = templates.emplace_back();
                model.name = row[1];
                model.tripleTower = row[1] == "minecraft:bastion/hoglin_stable/ramparts/ramparts_1";
                model.widerWall = row[1] == "minecraft:bastion/hoglin_stable/walls/side_wall_1";
                for (int r = 0; r < 4; ++r) {
                    Pos corner = rotate(span, r);
                    model.rotations[r].box = {
                        {std::min(0, corner.x), 0, std::min(0, corner.z)},
                        {std::max(0, corner.x), span.y, std::max(0, corner.z)}};
                }
            } else if (row[0] == "jigsaw") {
                for (int r = 0; r < 4; ++r) {
                    auto& connectors = templates.back().rotations[r].connectors;
                    if (connectors.size() == maxConnectors) throw std::runtime_error("Too many connectors");
                    connectors.push_back({rotate(pos(row, 1), r), rotateDirection(directionIds.at(row[4]), r),
                        rotateDirection(directionIds.at(row[5]), r), poolIds.at(row[6]),
                        id(connectorNames, row[7]), id(connectorNames, row[8]), row[9] == "1"});
                }
            } else if (row[0] == "mob") {
                auto& model = templates.back();
                if (row[1] == "minecraft:piglin") model.mob = Mob::Piglin;
                if (row[1] == "minecraft:piglin_brute") model.mob = Mob::Brute;
                model.mobY = std::stoi(row[3]);
            }
        }
        for (const auto& row : rows) {
            if (row[0] != "pool") continue;
            if (row[2] != "minecraft:empty") throw std::runtime_error("Expected empty fallback");
            auto& pool = pools[poolIds.at(row[1])];
            for (size_t i = 3; i < row.size(); i += 2) {
                int model = templateIds.at(row[i]);
                pool.hasPiglin |= templates[model].mob == Mob::Piglin;
                pool.weighted.insert(pool.weighted.end(), std::stoi(row[i+1]), model);
            }
            if (pool.weighted.size() > maxPoolSize) throw std::runtime_error("Pool too large");
            if (!pool.hasPiglin) continue;
            for (int model : pool.weighted) {
                const auto& variant = templates[model].rotations[0];
                if (variant.connectors.size() != 1 || variant.box.lo.x || variant.box.lo.y || variant.box.lo.z
                    || variant.box.hi.x || variant.box.hi.z
                    || (variant.box.hi.y != 0 && variant.box.hi.y != 2)) {
                    throw std::runtime_error("Unexpected piglin pool bounds");
                }
                const auto& connector = variant.connectors.front();
                if (connector.pos.x || connector.pos.y || connector.pos.z || connector.front != 1) {
                    throw std::runtime_error("Unexpected piglin connector");
                }
            }
        }
    }
};

struct Piece {
    int model, rotation, space, depth, previous;
    Pos origin;
    Box box;
};

struct Space {
    Box limits;
    int latest = -1;
};

struct Result {
    int startType, pieces, piglins, brutes, tripleTowers, widerWalls;
    bool match;
    double weight;
    bool rejected;
};

struct Screen {
    const Data& data;
    std::vector<Piece> pieces;
    std::vector<Space> spaces;
    std::vector<int> queue;

    explicit Screen(const Data& data) : data(data) {
        pieces.reserve(200);
        spaces.reserve(100);
        queue.reserve(200);
    }

    bool free(Box box, const Space& space) const {
        if (!space.limits.includes(box)) return false;
        for (int i = space.latest; i != -1; i = pieces[i].previous) {
            if (pieces[i].box.overlaps(box)) return false;
        }
        return true;
    }

    void place(Piece child) {
        Space& space = spaces[child.space];
        child.previous = space.latest;
        space.latest = pieces.size();
        if (child.depth < maxDepth) queue.push_back(pieces.size());
        pieces.push_back(child);
    }

    static void shuffleIndices(int* order, int length, Rng& rng) {
        for (int i = 0; i < length; ++i) order[i] = i;
        for (int i = length; i > 1; --i) std::swap(order[i-1], order[rng.nextInt(i)]);
    }

    bool modelFits(int id, const Connector& parent, Pos attachment, int space) const {
        for (const auto& variant : data.templates[id].rotations) {
            if (variant.connectors.size() != 1) throw std::runtime_error("Expected one mob connector");
            const auto& connector = variant.connectors.front();
            if (parent.attaches(connector) && free(variant.box.moved(attachment - connector.pos), spaces[space])) {
                return true;
            }
        }
        return false;
    }

    bool findMob(Piece& result, const Connector& parent, Pos attachment, int space, int depth,
                 const int* candidates, int size, Rng& rng) const {
        Box shortBox{attachment, attachment};
        Box tallBox{attachment, attachment + Pos{0,2,0}};
        bool shortFits = free(shortBox, spaces[space]);
        bool tallFits = shortFits && free(tallBox, spaces[space]);
        for (int i = 0; i < size; ++i) {
            int id = candidates[i];
            const auto& model = data.templates[id];
            bool tall = model.rotations[0].box.hi.y == 2;
            if ((!tall && !shortFits) || (tall && !tallFits)
                || parent.front != 0 || parent.target != model.rotations[0].connectors.front().name) {
                rng.nextInt(4);
                rng.nextInt(3);
                rng.nextInt(2);
                continue;
            }
            int rotations[4];
            shuffleIndices(rotations, 4, rng);
            for (int r : rotations) {
                if (parent.attaches(model.rotations[r].connectors.front())) {
                    result = {id, r, space, depth, -1, attachment, tall ? tallBox : shortBox};
                    return true;
                }
            }
        }
        return false;
    }

    bool findChild(Piece& result, const Connector& parent, Pos attachment, int space, int depth, Rng& rng,
                   double& weight) const {
        const auto& pool = data.pools[parent.pool];
        const auto& weighted = pool.weighted;
        if (weighted.empty()) return false;
        int candidates[maxPoolSize];
        int size = weighted.size();
        std::copy(weighted.begin(), weighted.end(), candidates);
        if (rng.independent && pool.hasPiglin && attachment.y + 1 >= 1 && attachment.y + 1 <= 512) {
            int safe = 0, unsafe = 0;
            size = 0;
            for (int id : weighted) {
                if (!modelFits(id, parent, attachment, space)) continue;
                if (data.templates[id].mob == Mob::Piglin) {
                    ++unsafe;
                } else {
                    ++safe;
                    candidates[size++] = id;
                }
            }
            if (unsafe) weight *= double(safe) / (safe + unsafe);
        }
        for (int i = size; i > 0; --i) std::swap(candidates[i-1], candidates[rng.nextInt(i)]);
        if (!rng.independent && pool.hasPiglin) {
            return findMob(result, parent, attachment, space, depth, candidates, size, rng);
        }
        for (int i = 0; i < size; ++i) {
            int id = candidates[i];
            const Template& model = data.templates[id];
            int rotations[4];
            shuffleIndices(rotations, 4, rng);
            for (int rotation : rotations) {
                const auto& variant = model.rotations[rotation];
                if (variant.connectors.empty()) continue;
                int order[maxConnectors];
                shuffleIndices(order, variant.connectors.size(), rng);
                for (size_t k = 0; k < variant.connectors.size(); ++k) {
                    const auto& connector = variant.connectors[order[k]];
                    if (!parent.attaches(connector)) continue;
                    Pos origin = attachment - connector.pos;
                    Box box = variant.box.moved(origin);
                    if (free(box, spaces[space])) {
                        result = {id, rotation, space, depth, -1, origin, box};
                        return true;
                    }
                }
            }
        }
        return false;
    }

    Result run(uint64_t seed, int chunkX, int chunkZ, bool stopAtPiglin, bool model, bool carver, bool priority) {
        pieces.clear();
        spaces.clear();
        queue.clear();
        uint64_t layoutSeed = seed;
        if (!carver) {
            Rng world(seed);
            uint64_t a = world.nextLong();
            uint64_t b = world.nextLong();
            layoutSeed = a * chunkX ^ b * chunkZ ^ seed;
        }
        Rng rng(layoutSeed, model);
        int rotation = rng.nextInt(4);
        const auto& starts = data.pools[data.start].weighted;
        int type = rng.nextInt(starts.size());
        int id = starts[type];
        Pos origin{chunkX * 16, groundY - 1, chunkZ * 16};
        Box root = data.templates[id].rotations[rotation].box.moved(origin);
        Pos middle{(root.lo.x + root.hi.x) / 2, groundY, (root.lo.z + root.hi.z) / 2};
        Pos radius{80,80,80};
        spaces.push_back({{middle - radius, middle + radius}});
        place({id, rotation, 0, 0, -1, origin, root});
        int piglins = 0, brutes = 0, tripleTowers = 0, widerWalls = 0;
        double weight = 1.0;
        for (size_t q = 0; q < queue.size(); ++q) {
            Piece parent = pieces[queue[q]];
            const auto& connectors = data.templates[parent.model].rotations[parent.rotation].connectors;
            int order[maxConnectors];
            shuffleIndices(order, connectors.size(), rng);
            int interior = -1;
            for (size_t i = 0; i < connectors.size(); ++i) {
                const auto& connector = connectors[order[i]];
                if (data.pools[connector.pool].weighted.empty()) continue;
                Pos attachment = parent.origin + connector.pos + directions[connector.front];
                int space = parent.space;
                if (parent.box.contains(attachment)) {
                    if (interior == -1) {
                        interior = spaces.size();
                        spaces.push_back({parent.box});
                    }
                    space = interior;
                }
                Piece child{};
                if (!findChild(child, connector, attachment, space, parent.depth + 1, rng, weight)) continue;
                const auto& model = data.templates[child.model];
                tripleTowers += model.tripleTower;
                widerWalls += model.widerWall;
                if (priority && (tripleTowers || widerWalls)) {
                    return {type, int(pieces.size()) + 1, piglins, brutes, tripleTowers, widerWalls, false, 0, true};
                }
                int y = child.origin.y + model.mobY;
                if (y >= 1 && y <= 512) {
                    piglins += model.mob == Mob::Piglin;
                    brutes += model.mob == Mob::Brute;
                    if (stopAtPiglin && piglins) {
                        return {type, int(pieces.size()) + 1, piglins, brutes, tripleTowers, widerWalls, false, 0, true};
                    }
                }
                place(child);
            }
        }
        return {type, int(pieces.size()), piglins, brutes, tripleTowers, widerWalls, !piglins && brutes, weight, false};
    }
};

uint64_t mix48(uint64_t index) {
    uint64_t seed = index & mask48;
    seed = ((seed ^ (seed >> 23)) * 0xBF58476D1CE4E5B9ULL) & mask48;
    seed = ((seed ^ (seed >> 21)) * 0x94D049BB133111EBULL) & mask48;
    return seed ^ (seed >> 24);
}

uint64_t stableCarverSeed(uint64_t index) {
    constexpr uint64_t mask46 = (1ULL << 46) - 1;
    // Permute the 46 free bits, then undo the initial rotation and start-pool draws.
    uint64_t v = index & mask46;
    v = ((v ^ (v >> 23)) * 0xBF58476D1CE4E5B9ULL) & mask46;
    v = ((v ^ (v >> 21)) * 0x94D049BB133111EBULL) & mask46;
    uint64_t second = (1ULL << 46) | (v ^ (v >> 24));
    uint64_t first = (second - 11) * inverseMultiplier & mask48;
    uint64_t initial = (first - 11) * inverseMultiplier & mask48;
    return initial ^ multiplier;
}

#ifndef BASTION_EMBEDDED
int main(int argc, char** argv) {
    if (argc != 8) throw std::invalid_argument("Usage: fast_bastion DATA START COUNT THREADS REGION_X REGION_Z MODE");
    Data data(argv[1]);
    uint64_t first = std::stoull(argv[2]);
    uint64_t count = std::stoull(argv[3]);
    int n = std::stoi(argv[4]);
    int regionX = std::stoi(argv[5]);
    int regionZ = std::stoi(argv[6]);
    std::string mode = argv[7];
    bool priority = mode == "carver-priority";
    bool carver = mode == "carver-stable" || priority;
    bool detail = mode == "model-detail";
    bool model = mode == "model" || detail;
    bool profile = mode == "profile" || model;
    bool stopAtPiglin = !profile && mode != "full";
    uint64_t regionOffset = 341873128712ULL * regionX + 132897987541ULL * regionZ + 30084232;
    struct Stats {
        uint64_t total = 0, hits = 0;
        uint64_t byType[4] = {}, pieces[4] = {};
        uint64_t rejectBy[5] = {};
    };
    std::vector<Stats> stats(n);
    std::vector<std::thread> workers;
    std::mutex output;
    auto startTime = std::chrono::steady_clock::now();
    for (int i = 0; i < n; ++i) {
        workers.emplace_back([&, i] {
            Screen screen(data);
            Stats& s = stats[i];
            for (uint64_t index = first + count*i/n; index < first + count*(i+1)/n; ++index) {
                uint64_t seed = carver ? stableCarverSeed(index) : mix48(index);
                int x = regionX;
                int z = regionZ;
                if (!carver) {
                    Rng rng(seed + regionOffset);
                    x = regionX * 27 + rng.nextInt(23);
                    z = regionZ * 27 + rng.nextInt(23);
                    if (rng.nextInt(5) < 2) continue;
                }
                ++s.total;
                Result result = screen.run(seed, x, z, stopAtPiglin, model, carver, priority);
                ++s.byType[result.startType];
                s.pieces[result.startType] += result.pieces;
                s.hits += result.match;
                for (int k = 0; k < 5; ++k) s.rejectBy[k] += result.rejected && result.pieces <= 8 + 8*k;
                if (result.match || mode == "check" || profile) {
                    std::lock_guard lock(output);
                    std::cout << (profile ? "PROFILE" : mode == "check" ? "CHECK" : carver ? "CARVER_HIT" : "HIT")
                              << '\t' << index << '\t' << seed << '\t'
                              << x << '\t' << z << '\t' << result.startType << '\t' << result.pieces << '\t'
                              << result.match;
                    if (profile) std::cout << '\t' << result.piglins << '\t' << result.brutes << '\t' << result.tripleTowers;
                    if (model) std::cout << '\t' << result.widerWalls << '\t' << (result.match ? result.weight : 0);
                    std::cout << '\n';
                    if (detail) {
                        for (const Piece& piece : screen.pieces) {
                            const auto& pieceModel = data.templates[piece.model];
                            std::cout << "PIECE\t" << index << '\t' << piece.depth << '\t' << pieceModel.name
                                      << '\t' << piece.origin.x - x * 16 << '\t' << piece.origin.y
                                      << '\t' << piece.origin.z - z * 16 << '\t' << piece.rotation << '\n';
                        }
                    }
                    if (result.match && !model) std::cout.flush();
                }
            }
        });
    }
    for (auto& thread : workers) thread.join();
    Stats sum;
    for (const auto& item : stats) {
        sum.total += item.total;
        sum.hits += item.hits;
        for (int i = 0; i < 4; ++i) {
            sum.byType[i] += item.byType[i];
            sum.pieces[i] += item.pieces[i];
        }
        for (int k = 0; k < 5; ++k) sum.rejectBy[k] += item.rejectBy[k];
    }
    double seconds = std::chrono::duration<double>(std::chrono::steady_clock::now() - startTime).count();
    std::cout << "DONE\t" << count << '\t' << sum.total << '\t' << sum.hits << '\t' << seconds
              << " s\t" << count / seconds << " seeds/s\n";
    for (int i = 0; i < 4; ++i) {
        if (!sum.byType[i]) continue;
        std::cout << "TYPE\t" << i << '\t' << sum.byType[i] << '\t'
                  << double(sum.pieces[i]) / sum.byType[i] << " mean pieces visited\n";
    }
    if (stopAtPiglin) {
        for (int k = 0; k < 5; ++k) {
            std::cout << "REJECT_BY\t" << 8 + 8*k << '\t' << sum.rejectBy[k] << '\t' << sum.total << '\n';
        }
    }
}
#endif
