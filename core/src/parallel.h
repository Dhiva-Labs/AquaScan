// Row-parallel loops for whole-page work (warp, filters, JPEG).
// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once

#include <algorithm>
#include <atomic>
#include <exception>
#include <thread>
#include <vector>

namespace aq {

// Threads used for page-size work. Phones mix fast and slow cores, so a bit
// more than half of them is used and rows are handed out in small blocks:
// a slow core simply takes fewer blocks. 0 (default) = automatic.
int worker_threads();
void set_worker_threads(int n);

// Calls fn(begin, end) for blocks covering [0, n). Runs on the calling thread
// alone when the work is small. When fn throws on any thread, the rest of the
// work is dropped and the first exception is thrown again on the calling
// thread, once all others have ended.
template <typename Fn>
void parallel_blocks(int n, int block, const Fn& fn, int min_parallel = 64) {
    if (n <= 0) return;
    block = std::max(1, block);
    const int want = std::min(worker_threads(), (n + block - 1) / block);
    if (want <= 1 || n < min_parallel) {
        fn(0, n);
        return;
    }
    std::atomic<int> next{0};
    std::atomic<bool> failed{false};
    std::exception_ptr error;
    auto work = [&]() noexcept {
        try {
            while (!failed.load(std::memory_order_relaxed)) {
                const int b = next.fetch_add(block, std::memory_order_relaxed);
                if (b >= n) return;
                fn(b, std::min(n, b + block));
            }
        } catch (...) {
            if (!failed.exchange(true)) error = std::current_exception();
        }
    };
    std::vector<std::thread> pool;
    try {
        pool.reserve(static_cast<size_t>(want - 1));
        for (int i = 1; i < want; ++i) pool.emplace_back(work);
    } catch (...) {
        // No more threads available: the ones that started, plus this one, do it all.
    }
    work();
    for (std::thread& t : pool) t.join();
    if (error) std::rethrow_exception(error);
}

}  // namespace aq
