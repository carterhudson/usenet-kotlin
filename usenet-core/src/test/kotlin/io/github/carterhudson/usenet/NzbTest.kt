package io.github.carterhudson.usenet

import kotlin.test.Test
import kotlin.test.assertEquals

class NzbTest {
    @Test
    fun `a subject's file name is found with or without its opening quote`() {
        assertEquals(
            expected = listOf("Show.S01E01.mkv", "[Group].Show-18.[1080p] [1080p].mkv", "Show.S01E01.mkv"),
            actual = listOf(
                fileName("[1/2] - \"Show.S01E01.mkv\" yEnc (1/2)"),
                fileName("[Group].Show-18.[1080p] [1080p].mkv\" yEnc  259321040 (1/362)"),
                fileName("Show.S01E01.mkv yEnc (1/2)"),
            ),
        )
    }

    @Test
    fun `files and segments parse in order`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE nzb PUBLIC "-//newzBin//DTD NZB 1.1//EN" "http://www.newzbin.com/DTD/nzb/nzb-1.1.dtd">
            <nzb xmlns="http://www.newzbin.com/DTD/2003/nzb">
              <file poster="p" date="1" subject="[1/2] - &quot;Show.S01E01.mkv&quot; yEnc (1/2)">
                <groups><group>alt.binaries.test</group></groups>
                <segments>
                  <segment bytes="200" number="2">b@x</segment>
                  <segment bytes="100" number="1">&lt;a@x&gt;</segment>
                </segments>
              </file>
            </nzb>
        """.trimIndent()

        val nzb = Nzb.parse(xml.toByteArray())

        assertEquals(
            expected = listOf(
                NzbFile(
                    name = "Show.S01E01.mkv",
                    segments = listOf(
                        NzbSegment(
                            number = 1,
                            encodedBytes = 100,
                            messageId = "a@x",
                        ),
                        NzbSegment(
                            number = 2,
                            encodedBytes = 200,
                            messageId = "b@x",
                        ),
                    ),
                ),
            ),
            actual = nzb.files,
        )
    }
}
