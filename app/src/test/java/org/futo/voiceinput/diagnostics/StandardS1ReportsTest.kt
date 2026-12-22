package org.futo.voiceinput.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Test

class StandardS1ReportsTest {
    @Test
    fun truncatedCleanupKeepsItsErrorCategory() {
        assertEquals(
            """{"errorCategory":"output_truncated","transcriptIncluded":false}""",
            StandardS1Reports.project("""{"errorCategory":"output_truncated"}""")
        )
    }
}
