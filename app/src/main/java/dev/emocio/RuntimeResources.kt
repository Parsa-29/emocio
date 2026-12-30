package dev.emocio

internal object RuntimeResources {
    const val reserveBytes = 192L * 1048576L

    fun profile(base: GuestLimits, power: Reading, diskBytes: Long?): GuestLimits {
        // Size QEMU at launch. Changing a live guest's memory or killing tasks would lose work.
        val constrained = (power.thermal ?: 0) >= 3 || (power.temperature ?: 0) >= 430 ||
            (power.charging == false && (power.level ?: 100) <= 15) ||
            (power.availableMiB ?: Int.MAX_VALUE) < 2048 ||
            (diskBytes ?: Long.MAX_VALUE) < 512L * 1048576L
        return if (constrained) GuestLimits(minOf(base.ramMiB, 1024), 1) else base
    }
}
