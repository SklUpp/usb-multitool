package usb.multitool

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import usb.files.FilesVolumeSession
import usb.files.UsbVolume
import usb.saf.SafBackupFolder
import usb.saf.SafTree
import usb.service.DiskController
import usb.service.OperationSubmitter

/**
 * Architecture fence: storage ports stay implemented by their owners and the
 * `usb.files` / `usb.saf` sources never import the UI or activity layers.
 */
class ArchPortsTest {
    @Test
    fun volumePortImplementedBySession() {
        val session: Any = FilesVolumeSession(
            currentAttachment = { null },
            openMounted = { _, _, _, _ -> error("unused") },
        )
        assertTrue(session is UsbVolume)
        assertTrue(UsbVolume::class.java.isAssignableFrom(FilesVolumeSession::class.java))
    }

    @Test
    fun treePortImplementedByBackupFolder() {
        assertTrue(SafTree::class.java.isAssignableFrom(SafBackupFolder::class.java))
    }

    @Test
    fun submitterPortImplementedByController() {
        val controller: Any = DiskController()
        assertTrue(controller is OperationSubmitter)
        assertTrue(OperationSubmitter::class.java.isAssignableFrom(DiskController::class.java))
    }

    @Test
    fun filesAndSafSourcesAvoidUiAndMultitoolImports() {
        val module = moduleDir()
        val roots = listOf(
            File(module, "src/main/kotlin/usb/files"),
            File(module, "src/main/kotlin/usb/saf"),
        )
        for (root in roots) {
            assertTrue("missing source root: $root", root.isDirectory)
        }
        val forbidden = listOf("import usb.ui.", "import usb.multitool.")
        val violations = mutableListOf<String>()
        var checked = 0
        for (root in roots) {
            root.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    checked++
                    file.readLines().forEachIndexed { index, line ->
                        val trimmed = line.trimStart()
                        if (forbidden.any { trimmed.startsWith(it) }) {
                            violations += "${file.relativeTo(module)}:${index + 1}: $trimmed"
                        }
                    }
                }
        }
        assertTrue("expected to scan port sources", checked > 0)
        assertEquals(
            "forbidden layer imports (allow-list is empty):\n" + violations.joinToString("\n"),
            0,
            violations.size,
        )
    }

    @Test
    fun domainPackagesDoNotImportShellOrUi() {
        val module = moduleDir()
        // image used to import usb.diagnostics and partition used to hold GptCriticalBackup
        // under usb.multitool; both cycles are closed, so fence them shut.
        val rules = mapOf(
            "src/main/kotlin/usb/image" to listOf("import usb.diagnostics.", "import usb.ui.", "import usb.multitool."),
            "src/main/kotlin/usb/partition" to listOf("import usb.ui.", "import usb.multitool."),
            "src/main/kotlin/usb/operation" to listOf("import usb.ui.", "import usb.multitool."),
        )
        val violations = mutableListOf<String>()
        var checked = 0
        for ((relative, forbidden) in rules) {
            val root = File(module, relative)
            assertTrue("missing source root: $root", root.isDirectory)
            root.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    checked++
                    file.readLines().forEachIndexed { index, line ->
                        val trimmed = line.trimStart()
                        if (forbidden.any { trimmed.startsWith(it) }) {
                            violations += "${file.relativeTo(module)}:${index + 1}: $trimmed"
                        }
                    }
                }
        }
        assertTrue("expected to scan domain sources", checked > 0)
        assertEquals(
            "domain packages must not depend on shell or UI layers:\n" + violations.joinToString("\n"),
            0,
            violations.size,
        )
    }

    private fun moduleDir(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (true) {
            if (File(dir, "src/main/kotlin/usb/files").isDirectory) return dir
            dir = dir.parentFile ?: error("cannot locate module dir from ${System.getProperty("user.dir")}")
        }
    }

    @Test
    fun uiAndMultitoolReachDiskOnlyThroughPort() {
        val module = moduleDir()
        // Production resolution is confined to the composition root and two documented
        // exceptions: the ViewModel's test default and process-IO teardown. Counts make a
        // regression inside those files (e.g. a submit reverting to get()) fail the fence.
        val allowedCounts = mapOf(
            "MainActivity.kt" to 1,
            "MainViewModel.kt" to 2,
            "SafPickerCoordinator.kt" to 1,
        )
        val roots = listOf(
            File(module, "src/main/kotlin/usb/multitool"),
            File(module, "src/main/kotlin/usb/ui"),
        )
        for (root in roots) assertTrue("missing source root: $root", root.isDirectory)
        val hits = roots.flatMap { root ->
            root.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .flatMap { file ->
                    file.readLines().withIndex()
                        .filter { (_, line) -> line.contains("DiskController.get()") }
                        .map { (index, _) -> file.name to index + 1 }
                        .asSequence()
                }
                .toList()
        }
        val unexpected = hits.filter { (name, _) -> name !in allowedCounts }
        assertTrue("direct DiskController.get() outside the port: $unexpected", unexpected.isEmpty())
        assertEquals(
            "resolution sites changed: $hits",
            allowedCounts,
            hits.groupingBy { it.first }.eachCount(),
        )
    }
}
