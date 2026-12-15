#include <cstring>

#include "check.h"

namespace aqt {
std::vector<TestCase>& registry() {
    static std::vector<TestCase> r;
    return r;
}
int g_failures = 0;
}  // namespace aqt

int main(int argc, char** argv) {
    const char* filter = argc > 1 ? argv[1] : nullptr;
    int run = 0, failed_tests = 0;
    for (const auto& t : aqt::registry()) {
        if (filter && !std::strstr(t.name, filter)) continue;
        const int before = aqt::g_failures;
        std::printf("[ RUN  ] %s\n", t.name);
        t.fn();
        ++run;
        if (aqt::g_failures != before) {
            ++failed_tests;
            std::printf("[ FAIL ] %s\n", t.name);
        } else {
            std::printf("[  OK  ] %s\n", t.name);
        }
    }
    std::printf("%d tests, %d failed\n", run, failed_tests);
    return failed_tests == 0 ? 0 : 1;
}
