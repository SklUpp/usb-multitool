package usb.ui

import org.junit.Test

/**
 * JUnit entry point for the host self-check. [UiStateHostCheck.main] stays callable
 * directly (scripts/run-ui-host-check.sh) and runs here under Gradle and the
 * host JUnit script; a failed require() fails this test.
 */
class UiStateHostCheckTest {
    @Test
    fun hostCheckPasses() {
        UiStateHostCheck.main(emptyArray())
    }
}
