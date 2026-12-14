#include <jni.h>

#if defined(__aarch64__)
#include <asm/hwcap.h>
#include <sys/auxv.h>
#elif defined(__x86_64__)
#include <cpuid.h>
#endif

extern "C" JNIEXPORT jboolean JNICALL
Java_io_github_ngoroth_offlinetranslator_tencent_TencentCpuFeatures_supportsSimd(JNIEnv *, jobject) {
#if defined(__aarch64__)
    // Match -march=armv8-a+dotprod+fp16+i8mm without raising the baseline ISA.
    constexpr unsigned long required = HWCAP_ASIMDDP | HWCAP_FPHP | HWCAP_ASIMDHP;
    return (getauxval(AT_HWCAP) & required) == required && (getauxval(AT_HWCAP2) & HWCAP2_I8MM) != 0;
#elif defined(__x86_64__)
    unsigned eax, ebx, ecx, edx;
    constexpr unsigned required = bit_AVX | bit_F16C | bit_FMA | bit_OSXSAVE;
    if (!__get_cpuid(1, &eax, &ebx, &ecx, &edx) || (ecx & required) != required)
        return JNI_FALSE;
    // OSXSAVE makes XGETBV legal; AVX also needs OS-managed XMM and YMM state.
    __asm__("xgetbv" : "=a"(eax), "=d"(edx) : "c"(0));
    if ((eax & 0x6) != 0x6) return JNI_FALSE;
    return __get_cpuid_count(7, 0, &eax, &ebx, &ecx, &edx) && (ebx & bit_AVX2);
#else
    return JNI_FALSE;
#endif
}
