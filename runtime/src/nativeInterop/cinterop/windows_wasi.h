#ifndef KWA_WINDOWS_WASI_H
#define KWA_WINDOWS_WASI_H

#include <stdint.h>
#include <windows.h>
#include <bcrypt.h>

/* Copy FILETIME fields rather than casting a pointer with different alignment. */
#define KWA_FILETIME_TICKS(time) (((uint64_t)(time).dwHighDateTime << 32) | (time).dwLowDateTime)

static inline uint64_t kwa_windows_wasi_realtime_ticks(void) {
    FILETIME time;
    GetSystemTimePreciseAsFileTime(&time);
    return KWA_FILETIME_TICKS(time);
}

static inline uint64_t kwa_windows_wasi_performance_frequency(void) {
    LARGE_INTEGER frequency;
    if (!QueryPerformanceFrequency(&frequency) || frequency.QuadPart <= 0) return 0;
    return (uint64_t)frequency.QuadPart;
}

static inline uint64_t kwa_windows_wasi_monotonic_nanoseconds(uint64_t frequency) {
    LARGE_INTEGER counter;
    if (frequency == 0 || !QueryPerformanceCounter(&counter) || counter.QuadPart < 0)
        return UINT64_MAX;
    /* The counter times one billion can overflow 64 bits long before the final quotient. */
    __uint128_t nanos = (__uint128_t)(uint64_t)counter.QuadPart * UINT64_C(1000000000) / frequency;
    return nanos <= INT64_MAX ? (uint64_t)nanos : UINT64_MAX;
}

static inline int kwa_windows_wasi_cpu_ticks(int thread, uint64_t *kernel, uint64_t *user) {
    FILETIME created, exited, kernel_time, user_time;
    BOOL ok = thread
        ? GetThreadTimes(GetCurrentThread(), &created, &exited, &kernel_time, &user_time)
        : GetProcessTimes(GetCurrentProcess(), &created, &exited, &kernel_time, &user_time);
    if (ok) {
        *kernel = KWA_FILETIME_TICKS(kernel_time);
        *user = KWA_FILETIME_TICKS(user_time);
    }
    return ok;
}

/* A negative due time is relative. The timer is local to this wait. */
static inline int kwa_windows_wasi_sleep(int64_t relative_ticks) {
    HANDLE timer = CreateWaitableTimerW(NULL, FALSE, NULL);
    if (!timer) return 0;
    LARGE_INTEGER due;
    due.QuadPart = relative_ticks;
    int completed = SetWaitableTimer(timer, &due, 0, NULL, NULL, FALSE)
        && WaitForSingleObject(timer, INFINITE) == WAIT_OBJECT_0;
    CloseHandle(timer);
    return completed;
}

static inline int kwa_windows_wasi_random(uint8_t *buffer, uint32_t length) {
    return BCryptGenRandom(NULL, buffer, length, BCRYPT_USE_SYSTEM_PREFERRED_RNG) == 0;
}

#undef KWA_FILETIME_TICKS

#endif
