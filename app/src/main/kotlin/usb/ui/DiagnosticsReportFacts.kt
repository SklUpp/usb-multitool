package usb.ui

import usb.fs.FilesystemUsage

/**
 * Pure snapshot of the diagnostics facts not already covered by the SMART table.
 * Kept separate from MainActivity so the report content stays deterministic and testable.
 */
fun diagnosticsReportFacts(live: AppUiState): List<ReportFact> = buildList {
    live.f3Result?.let { f3 ->
        add(
            ReportFact(
                name = "F3 fake-capacity probe",
                value = "type=${f3.fakeType.name}, real=${f3.realSizeBytes}, " +
                    "announced=${f3.announcedSizeBytes}, wrap=${f3.wrap}",
                status = if (f3.restoredOk) "restored" else "RESTORE FAILED",
            ),
        )
    }
    // Drop a stale outcome whose partition was deleted or recreated since the check.
    live.exfatCheckOutcome
        ?.takeIf { outcome -> live.partitions.any { it.id == outcome.partitionId } }
        ?.let { exfat ->
            add(
                ReportFact(
                    name = "exFAT check (partition ${exfat.partitionId})",
                    value = exfat.summary,
                    status = when {
                        exfat.repaired -> "repaired"
                        exfat.clean -> "clean"
                        else -> "errors found"
                    },
                ),
            )
        }
    if (live.smartResult == null) {
        // Absence of SMART rows must not read as "healthy".
        add(ReportFact("SMART telemetry", "not run"))
    }
    add(ReportFact("Partition scheme", live.partitionScheme?.name ?: "unknown"))
    val sectorSize = live.diskSectorSize.coerceAtLeast(1).toULong()
    live.partitions.filterNot { it.wholeDisk }.forEach { partition ->
        val sizeBytes = partition.sectorCount?.let { sectors -> sectors * sectorSize }
        val usage = live.partitionUsageSnapshot(partition)?.usage
        val usageFact = when (usage) {
            is FilesystemUsage.Known ->
                "usedBytes=${usage.space.usedBytes}, totalBytes=${usage.space.totalBytes}"
            is FilesystemUsage.Unavailable ->
                "unavailable (${usage.reason.name})"
            null -> "not measured"
        }
        val flags = buildList {
            if (partition.readOnly) add("read-only")
            if (partition.isEfiType) add("efi-type")
            if (partition.bootable) add("bootable")
        }.joinToString("|")
        add(
            ReportFact(
                name = if (partition.name.isBlank()) {
                    "Partition ${partition.id}"
                } else {
                    "Partition ${partition.id} (${partition.name})"
                },
                value = buildString {
                    append("fs=").append(partition.filesystemId?.name ?: "none")
                    append(", startLba=").append(partition.startLba ?: "?")
                    append(", sectors=").append(partition.sectorCount ?: "?")
                    sizeBytes?.let { append(", sizeBytes=").append(it) }
                    if (flags.isNotEmpty()) append(", flags=").append(flags)
                    append(", usage=").append(usageFact)
                },
            ),
        )
    }
    live.freeRegions.forEach { region ->
        val sizeBytes = region.sectorCount * sectorSize
        add(
            ReportFact(
                name = "Free region @${region.startLba}",
                value = "startLba=${region.startLba}, sectors=${region.sectorCount}, " +
                    "sizeBytes=$sizeBytes",
            ),
        )
    }
    add(ReportFact("Ventoy store", live.ventoyStoreState.toString()))
    live.installedVentoyRelease?.let { add(ReportFact("Ventoy installed", it)) }
    live.upstreamVentoyRelease?.let { add(ReportFact("Ventoy upstream", it)) }
}
