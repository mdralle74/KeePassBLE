package de.example.keepassble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.linguafranca.pwdb.Entry
import org.linguafranca.pwdb.format.KdbxCredentials
import org.linguafranca.pwdb.kdbx.jackson.KdbxDatabase
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class KdbxUnlockTest {
    @Test
    fun readsDatabaseWithPasswordAndKeyFile() {
        val password = "test-password".toByteArray(Charsets.UTF_8)
        val keyFile = ByteArray(32) { it.toByte() }
        val database = KdbxDatabase()
        database.getRootGroup().addEntry("Test entry")

        val encrypted = ByteArrayOutputStream()
        ByteArrayInputStream(keyFile).use { keyStream ->
            database.write(KdbxCredentials(password, keyStream), encrypted)
        }

        val opened = ByteArrayInputStream(encrypted.toByteArray()).use { databaseStream ->
            ByteArrayInputStream(keyFile).use { keyStream ->
                KdbxDatabase.read(KdbxCredentials(password, keyStream), databaseStream)
            }
        }

        val entries = opened.findEntries("")
        assertEquals(1, entries.size)
        assertEquals("Test entry", entries.single().getProperty(Entry.STANDARD_PROPERTY_NAME_TITLE))
    }

    @Test
    fun rejectsIncorrectPasswordOrKeyFile() {
        val password = "test-password".toByteArray(Charsets.UTF_8)
        val keyFile = ByteArray(32) { it.toByte() }
        val database = KdbxDatabase()
        val encrypted = ByteArrayOutputStream()
        ByteArrayInputStream(keyFile).use { keyStream ->
            database.write(KdbxCredentials(password, keyStream), encrypted)
        }

        assertThrows(Exception::class.java) {
            ByteArrayInputStream(encrypted.toByteArray()).use { databaseStream ->
                ByteArrayInputStream(ByteArray(32) { (it + 1).toByte() }).use { keyStream ->
                    KdbxDatabase.read(KdbxCredentials(password, keyStream), databaseStream)
                }
            }
        }

        assertThrows(Exception::class.java) {
            ByteArrayInputStream(encrypted.toByteArray()).use { databaseStream ->
                ByteArrayInputStream(keyFile).use { keyStream ->
                    KdbxDatabase.read(
                        KdbxCredentials("wrong-password".toByteArray(Charsets.UTF_8), keyStream),
                        databaseStream
                    )
                }
            }
        }
    }
}
