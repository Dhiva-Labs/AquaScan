// Minimal test harness: no dependencies, works with any compiler.
#pragma once

#include <cstdio>
#include <functional>
#include <string>
#include <vector>

namespace aqt {

struct TestCase {
    const char* name;
    std::function<void()> fn;
};

std::vector<TestCase>& registry();
extern int g_failures;

struct Registrar {
    Registrar(const char* name, std::function<void()> fn) { registry().push_back({name, std::move(fn)}); }
};

}  // namespace aqt

#define AQ_CAT2(a, b) a##b
#define AQ_CAT(a, b) AQ_CAT2(a, b)
#define TEST(name)                                                         \
    static void name();                                                    \
    static aqt::Registrar AQ_CAT(reg_, name)(#name, name);                 \
    static void name()

#define CHECK(cond)                                                                  \
    do {                                                                             \
        if (!(cond)) {                                                               \
            std::fprintf(stderr, "  FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond);   \
            ++aqt::g_failures;                                                       \
        }                                                                            \
    } while (0)

#define CHECK_MSG(cond, ...)                                                         \
    do {                                                                             \
        if (!(cond)) {                                                               \
            std::fprintf(stderr, "  FAIL %s:%d: %s: ", __FILE__, __LINE__, #cond);   \
            std::fprintf(stderr, __VA_ARGS__);                                       \
            std::fprintf(stderr, "\n");                                              \
            ++aqt::g_failures;                                                       \
        }                                                                            \
    } while (0)
