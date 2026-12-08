#pragma once

#include "bastion_prefix.h"

template<int Limit>
__global__ void screenBastions(const prefix::Tables* tables, prefix::u64 index, unsigned batch,
                               int blockX, int blockZ, bool priority, unsigned* survivors, unsigned* count) {
    unsigned i = blockIdx.x * blockDim.x + threadIdx.x;
    if (i >= batch) return;
    prefix::Board<Limit> board;
    auto result = board.run(*tables, prefix::secondState(index + i), blockX, blockZ, priority);
    if (result.outcome != prefix::Reject) {
        survivors[atomicAdd(count, 1U)] = i;
    }
}
