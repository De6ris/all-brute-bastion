#define BASTION_EMBEDDED
#include "fast_bastion.cpp"

#ifdef __CUDACC__
#include <cuda_runtime.h>
#include "bastion_prefix_kernel.h"
#else
#include "bastion_prefix.h"
#endif

#include <memory>
#include <tuple>

static prefix::Local pack(Pos p) {
    if (p.x < -128 || p.x > 127 || p.y < -128 || p.y > 127 || p.z < -128 || p.z > 127) {
        throw std::runtime_error("Template exceeds the signed byte coordinate range");
    }
    return {prefix::s8(p.x), prefix::s8(p.y), prefix::s8(p.z)};
}

static std::unique_ptr<prefix::Tables> packStable(const Data& data) {
    auto tables = std::make_unique<prefix::Tables>();
    int root = data.pools[data.start].weighted.at(1);
    if (data.pools[data.start].weighted.size() != 4 || data.templates[root].name != "minecraft:bastion/hoglin_stable/air_base") {
        throw std::runtime_error("The stable start must have index 1 in a pool of four");
    }

    std::vector<int> modelIds{root}, poolIds;
    auto add = [](std::vector<int>& ids, int id) {
        auto at = std::find(ids.begin(), ids.end(), id);
        if (at != ids.end()) return int(at - ids.begin());
        ids.push_back(id);
        return int(ids.size()) - 1;
    };
    for (size_t m = 0; m < modelIds.size(); ++m) {
        for (const auto& joint : data.templates[modelIds[m]].rotations[0].connectors) {
            add(poolIds, joint.pool);
            for (int candidate : data.pools[joint.pool].weighted) add(modelIds, candidate);
        }
    }
    if (modelIds.size() > prefix::models || poolIds.size() > prefix::pools) {
        throw std::runtime_error("Stable template graph exceeds the packed table capacities");
    }
    tables->rootModel = 0;

    for (int i = 1; i <= prefix::maxShuffle; ++i) {
        tables->cutoff[i] = (1ULL << 31) / i * i;
        tables->reciprocal[i] = prefix::u32((1ULL << 32) / i);
    }
    for (size_t p = 0; p < poolIds.size(); ++p) {
        const auto& source = data.pools[poolIds[p]];
        auto& pool = tables->pool[p];
        if (source.weighted.size() > prefix::maxShuffle) throw std::runtime_error("Packed pool too large");
        pool.count = source.weighted.size();
        pool.piglinPool = source.hasPiglin;
        for (int i = 0; i < pool.count; ++i) {
            pool.items[i] = add(modelIds, source.weighted[i]);
            if (!pool.piglinPool) continue;
            const auto& joint = data.templates[source.weighted[i]].rotations[0].connectors.front();
            if (joint.top < 2 || !data.pools[joint.pool].weighted.empty()) {
                throw std::runtime_error("Mob rotation cannot be elided");
            }
        }
    }

    std::vector<Connector> signatures;
    int next = 0;
    for (size_t m = 0; m < modelIds.size(); ++m) {
        const auto& model = data.templates[modelIds[m]];
        for (int r = 0; r < 4; ++r) {
            const auto& variant = model.rotations[r];
            auto& dest = tables->variant[m * 4 + r];
            if (variant.connectors.size() > prefix::maxShuffle || next + variant.connectors.size() > prefix::connectors) {
                throw std::runtime_error("Too many packed jigsaws");
            }
            dest.box = {pack(variant.box.lo), pack(variant.box.hi)};
            dest.first = next;
            dest.count = variant.connectors.size();
            dest.flags = (model.mob == Mob::Piglin ? prefix::piglin : 0)
                         | (model.mob == Mob::Brute ? prefix::brute : 0)
                         | (model.tripleTower || model.widerWall ? prefix::avoidShape : 0);
            dest.mobY = prefix::s8(model.mobY);
            if (m == tables->rootModel &&
                (std::abs(variant.box.lo.x + variant.box.hi.x) >= 94 || std::abs(variant.box.lo.z + variant.box.hi.z) >= 94)) {
                throw std::runtime_error("The stable search bounds exceed signed byte coordinates");
            }
            for (const auto& joint : variant.connectors) {
                auto key = [](const Connector& c) { return std::tie(c.front, c.top, c.rollable, c.target); };
                auto at = std::find_if(signatures.begin(), signatures.end(), [&](const Connector& c) { return key(c) == key(joint); });
                int signature = int(at - signatures.begin());
                if (at == signatures.end()) {
                    if (signature >= prefix::signatures) throw std::runtime_error("Too many jigsaw signatures");
                    signatures.push_back(joint);
                }
                if ((joint.front == 0 && joint.top < 2) || joint.name > 255 || joint.target > 255) {
                    throw std::runtime_error("Unsupported jigsaw signature");
                }
                int pool = add(poolIds, joint.pool);
                tables->connector[next++] = {pack(joint.pos), prefix::u8(pool), prefix::u8(joint.front),
                                             prefix::u8(signature), prefix::u8(joint.target), prefix::u8(joint.name)};
            }
        }
    }
    for (size_t s = 0; s < signatures.size(); ++s) {
        for (size_t i = 0; i < modelIds.size() * 4; ++i) {
            const auto& joints = data.templates[modelIds[i / 4]].rotations[i % 4].connectors;
            for (size_t j = 0; j < joints.size(); ++j) {
                if (signatures[s].attaches(joints[j])) tables->match[s][i] |= prefix::u16(1U << j);
            }
        }
    }
    return tables;
}

struct Scan {
    uint64_t first, count;
    int chunkX, chunkZ, cutoff, cpus;
    bool priority;
};

template<int Limit>
static prefix::Result runPrefix(const prefix::Tables& tables, const Scan& scan, uint64_t state) {
    prefix::Board<Limit> board;
    return board.run(tables, state, scan.chunkX * 16, scan.chunkZ * 16, scan.priority);
}

static void checkRandom(const prefix::Tables& tables) {
    Rng reference(0);
    for (int bound = 1; bound <= prefix::maxShuffle; ++bound) {
        uint64_t cutoff = tables.cutoff[bound];
        for (uint64_t roll = cutoff - 2; roll <= cutoff + 1 && roll < (1ULL << 31); ++roll) {
            // Force the next Java draw to hit the bounded-integer rejection boundary.
            uint64_t state = (((roll << 17) - 11) * prefix::lcgInverse) & prefix::lcgMask;
            reference.state = state;
            prefix::Random random{state, tables};
            if (random.next(bound) != reference.nextInt(bound) || random.state != reference.state) {
                throw std::runtime_error("Bounded RNG mismatch");
            }
            reference.state = state;
            random.state = state;
            random.skipJigsawShuffle(bound);
            for (int remaining = bound; remaining >= 2; --remaining) reference.nextInt(remaining);
            if (random.state != reference.state) throw std::runtime_error("Shuffle RNG mismatch");
        }
    }
}

static prefix::Result runPrefix(const prefix::Tables& tables, const Scan& scan, uint64_t state) {
    switch (scan.cutoff) {
        case 8: return runPrefix<8>(tables, scan, state);
        case 16: return runPrefix<16>(tables, scan, state);
        case 20: return runPrefix<20>(tables, scan, state);
        default: return runPrefix<24>(tables, scan, state);
    }
}

struct Totals {
    uint64_t survivors = 0, hits = 0;
};

static void printHit(const Scan& scan, uint64_t index, uint64_t seed, Result result) {
    std::cout << "CARVER_HIT\t" << index << '\t' << seed << '\t' << scan.chunkX << '\t' << scan.chunkZ
              << "\t1\t" << result.pieces << "\t1" << std::endl;
}

static Totals scanCpu(const Data& data, const prefix::Tables& tables, const Scan& scan, bool check) {
    std::vector<Totals> partial(scan.cpus);
    std::vector<std::thread> threads;
    std::mutex output;
    std::exception_ptr mismatch;
    for (int t = 0; t < scan.cpus; ++t) {
        threads.emplace_back([&, t] {
            try {
                Screen reference(data);
                auto& totals = partial[t];
                uint64_t begin = scan.first + scan.count * t / scan.cpus;
                uint64_t end = scan.first + scan.count * (t + 1) / scan.cpus;
                for (uint64_t index = begin; index < end; ++index) {
                    auto state = prefix::secondState(index);
                    auto prefixResult = runPrefix(tables, scan, state);
                    bool survivor = prefixResult.outcome != prefix::Reject;
                    totals.survivors += survivor;
                    if (!survivor && !check) continue;
                    uint64_t seed = prefix::carverSeed(state);
                    Result full = reference.run(seed, scan.chunkX, scan.chunkZ, true, false, true, scan.priority);
                    if (check) {
                        auto expected = full.rejected && full.pieces <= scan.cutoff ? prefix::Reject
                                : full.pieces >= scan.cutoff ? prefix::Continue : full.match ? prefix::Match : prefix::Reject;
                        int pieces = std::min(full.pieces, scan.cutoff);
                        if (seed != stableCarverSeed(index) || full.startType != 1 ||
                            prefixResult.outcome != expected || prefixResult.pieces != pieces) {
                            throw std::runtime_error("Prefix mismatch at index " + std::to_string(index));
                        }
                    }
                    if (!full.match) continue;
                    ++totals.hits;
                    std::lock_guard lock(output);
                    printHit(scan, index, seed, full);
                }
            } catch (...) {
                std::lock_guard lock(output);
                if (!mismatch) mismatch = std::current_exception();
            }
        });
    }
    for (auto& thread : threads) thread.join();
    if (mismatch) std::rethrow_exception(mismatch);
    Totals totals;
    for (auto result : partial) {
        totals.survivors += result.survivors;
        totals.hits += result.hits;
    }
    return totals;
}

#ifdef __CUDACC__
static void requireCuda(cudaError_t status) {
    if (status != cudaSuccess) throw std::runtime_error(cudaGetErrorString(status));
}

template<class T>
class DeviceBuffer {
    T* ptr;
public:
    explicit DeviceBuffer(size_t size) { requireCuda(cudaMalloc(reinterpret_cast<void**>(&ptr), size * sizeof(T))); }
    ~DeviceBuffer() { cudaFree(ptr); }
    DeviceBuffer(const DeviceBuffer&) = delete;
    T* get() const { return ptr; }
};

template<int Limit>
static Totals scanGpu(const Data& data, const prefix::Tables& tables, const Scan& scan,
                      unsigned batchSize, unsigned blockSize, bool check) {
    DeviceBuffer<prefix::Tables> deviceTables(1);
    DeviceBuffer<unsigned> survivors(batchSize), count(1);
    requireCuda(cudaMemcpy(deviceTables.get(), &tables, sizeof(tables), cudaMemcpyHostToDevice));
    std::vector<unsigned> offsets;
    Screen reference(data);
    Totals totals;
    auto launch = [&](uint64_t done) {
        unsigned batch = unsigned(std::min<uint64_t>(batchSize, scan.count - done));
        requireCuda(cudaMemset(count.get(), 0, sizeof(unsigned)));
        screenBastions<Limit><<<(batch + blockSize - 1) / blockSize, blockSize>>>(
                deviceTables.get(), scan.first + done, batch, scan.chunkX * 16, scan.chunkZ * 16, scan.priority,
                survivors.get(), count.get());
        requireCuda(cudaGetLastError());
        return batch;
    };
    unsigned batch = launch(0);
    for (uint64_t done = 0; done < scan.count; ) {
        uint64_t first = scan.first + done;
        unsigned found;
        requireCuda(cudaMemcpy(&found, count.get(), sizeof(found), cudaMemcpyDeviceToHost));
        if (found > batch) throw std::runtime_error("Invalid GPU survivor count");
        offsets.resize(found);
        if (found) requireCuda(cudaMemcpy(offsets.data(), survivors.get(), found * sizeof(unsigned), cudaMemcpyDeviceToHost));
        uint64_t next = done + batch;
        // The CPU now owns this batch's offsets. Reuse the device buffers while the CPU verifies them.
        unsigned nextBatch = next < scan.count ? launch(next) : 0;
        if (check) {
            std::sort(offsets.begin(), offsets.end());
            size_t at = 0;
            for (unsigned i = 0; i < batch; ++i) {
                auto result = runPrefix<Limit>(tables, scan, prefix::secondState(first + i));
                bool deviceSurvives = at < offsets.size() && offsets[at] == i;
                if (deviceSurvives != (result.outcome != prefix::Reject)) {
                    throw std::runtime_error("GPU and CPU prefix disagree at index " + std::to_string(first + i));
                }
                at += deviceSurvives;
            }
            if (at != offsets.size()) throw std::runtime_error("Duplicate or invalid GPU survivor");
        }
        int verifiers = std::min(scan.cpus, 1 + int(offsets.size() / 512));
        if (verifiers == 1) {
            for (unsigned offset : offsets) {
                uint64_t index = first + offset;
                uint64_t seed = prefix::carverSeed(prefix::secondState(index));
                Result result = reference.run(seed, scan.chunkX, scan.chunkZ, true, false, true, scan.priority);
                if (!result.match) continue;
                ++totals.hits;
                printHit(scan, index, seed, result);
            }
        } else {
            std::mutex output;
            std::vector<std::thread> workers;
            for (int t = 0; t < verifiers; ++t) {
                workers.emplace_back([&, t] {
                    Screen full(data);
                    for (size_t i = offsets.size() * t / verifiers; i < offsets.size() * (t + 1) / verifiers; ++i) {
                        uint64_t index = first + offsets[i];
                        uint64_t seed = prefix::carverSeed(prefix::secondState(index));
                        Result result = full.run(seed, scan.chunkX, scan.chunkZ, true, false, true, scan.priority);
                        if (!result.match) continue;
                        std::lock_guard lock(output);
                        ++totals.hits;
                        printHit(scan, index, seed, result);
                    }
                });
            }
            for (auto& worker : workers) worker.join();
        }
        totals.survivors += found;
        done = next;
        batch = nextBatch;
        std::cout << "BATCH\t" << (scan.first + done) << '\t' << found << '\t' << totals.hits << std::endl;
    }
    return totals;
}
#endif

int main(int argc, char** argv) try {
    if (argc < 10 || argc > 12) {
        throw std::invalid_argument("Usage: bastion_cuda TABLE START COUNT CX CZ stable|priority 8|16|20|24 check|cpu|gpu|gpu-check CPUS [GPU_BATCH [GPU_BLOCK]]");
    }
    std::string selection = argv[6], mode = argv[8];
    Scan scan{std::stoull(argv[2]), std::stoull(argv[3]), std::stoi(argv[4]), std::stoi(argv[5]),
              std::stoi(argv[7]), std::stoi(argv[9]), selection == "priority"};
    if (!scan.count || scan.first >= prefix::seedRange || scan.count > prefix::seedRange - scan.first ||
        scan.chunkX < -1875000 || scan.chunkX > 1875000 || scan.chunkZ < -1875000 || scan.chunkZ > 1875000 ||
        (selection != "stable" && !scan.priority) ||
        (scan.cutoff != 8 && scan.cutoff != 16 && scan.cutoff != 20 && scan.cutoff != 24) ||
        scan.cpus < 1 || scan.cpus > 256) {
        throw std::invalid_argument("Invalid range, chunk, selection, cutoff, or CPU count");
    }
    Data data(argv[1]);
    auto tables = packStable(data);
    auto begun = std::chrono::steady_clock::now();
    Totals result;
    if (mode == "check" || mode == "cpu") {
        if (mode == "check") checkRandom(*tables);
        result = scanCpu(data, *tables, scan, mode == "check");
    } else if (mode == "gpu" || mode == "gpu-check") {
#ifdef __CUDACC__
        uint64_t batch = argc >= 11 ? std::stoull(argv[10]) : (1U << 22);
        unsigned block = argc == 12 ? std::stoul(argv[11]) : 128;
        if (!batch || batch > (1U << 26)) throw std::invalid_argument("Invalid GPU batch size");
        if (block != 64 && block != 128 && block != 256) throw std::invalid_argument("GPU_BLOCK must be 64, 128, or 256");
        requireCuda(cudaSetDeviceFlags(cudaDeviceScheduleBlockingSync));
        bool check = mode == "gpu-check";
        switch (scan.cutoff) {
            case 8: result = scanGpu<8>(data, *tables, scan, unsigned(batch), block, check); break;
            case 16: result = scanGpu<16>(data, *tables, scan, unsigned(batch), block, check); break;
            case 20: result = scanGpu<20>(data, *tables, scan, unsigned(batch), block, check); break;
            default: result = scanGpu<24>(data, *tables, scan, unsigned(batch), block, check); break;
        }
#else
        throw std::invalid_argument("Build this file with nvcc to run GPU mode");
#endif
    } else {
        throw std::invalid_argument("Expected check, cpu, gpu, or gpu-check mode");
    }
    double seconds = std::chrono::duration<double>(std::chrono::steady_clock::now() - begun).count();
    std::cout << "DONE\t" << mode << '\t' << selection << '\t' << scan.cutoff << '\t' << scan.first << '\t'
              << scan.first + scan.count << '\t' << result.survivors << '\t' << result.hits << '\t' << seconds
              << " s\t" << scan.count / seconds << " layouts/s\n";
    return 0;
} catch (const std::exception& error) {
    std::cerr << error.what() << '\n';
    return 1;
}
