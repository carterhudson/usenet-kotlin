package io.github.carterhudson.usenet

import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NntpConnectionTest {
    @Test
    fun `logs in reads bodies and checks articles`() {
        val server = ServerSocket(0)
        val received = mutableListOf<String>()
        thread {
            server.accept().use { client ->
                val reader = client.getInputStream().bufferedReader(Charsets.ISO_8859_1)
                val writer = client.getOutputStream()
                fun reply(text: String) = writer.write(text.toByteArray(Charsets.ISO_8859_1))

                reply("200 welcome\r\n")
                while (true) {
                    val line = reader.readLine() ?: break
                    received += line
                    when {
                        line.startsWith("AUTHINFO USER") -> reply("381 password\r\n")
                        line.startsWith("AUTHINFO PASS") -> reply("281 ok\r\n")
                        line == "BODY <a@x>" -> reply("222 body\r\nfirst\r\n..dotted\r\n.\r\n")
                        line == "STAT <a@x>" -> reply("223 exists\r\n")
                        line == "STAT <gone@x>" -> reply("430 no such article\r\n")
                        line == "QUIT" -> break
                    }
                }
            }
        }

        val connection = NntpConnection(Socket("127.0.0.1", server.localPort)).open(
            user = "me",
            password = "secret",
        )

        assertContentEquals(
            expected = "first\n.dotted\n".toByteArray(),
            actual = connection.body("a@x"),
        )
        assertTrue(connection.has("a@x"))
        assertFalse(connection.has("gone@x"))
        connection.close()
        assertEquals(
            expected = "AUTHINFO USER me",
            actual = received.first(),
        )
    }
}
