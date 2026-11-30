package io.github.reyanna.simo.backup

import org.junit.Assert.*
import org.junit.Test

class BackupSchemaTest {
    private fun obj(sql: String, type: String = "table", name: String = "work") = SchemaObject(type, name, "work", schemaSqlTokens(sql))
    @Test fun schemaFormattingAndIdentifierQuotesDoNotBreakMigrationCompatibility() {
        assertEquals(schemaSqlTokens("CREATE TABLE work (id INTEGER, title TEXT DEFAULT 'A B');"), schemaSqlTokens("create /*comment*/ table \"work\"( id integer,title text default 'A B' )"))
        assertEquals(schemaSqlTokens("CREATE TABLE [work](id INTEGER)"), schemaSqlTokens("CREATE TABLE `work`(id INTEGER)"))
    }
    @Test fun sqlStringLiteralsRemainExact() {
        assertNotEquals(schemaSqlTokens("DEFAULT 'A B'"), schemaSqlTokens("DEFAULT 'AB'"))
        assertNotEquals(schemaSqlTokens("DEFAULT 'A B'"), schemaSqlTokens("DEFAULT 'a b'"))
        assertNotEquals(schemaSqlTokens("DEFAULT 'a''b'"), schemaSqlTokens("DEFAULT 'ab'"))
    }
    @Test fun emptyDatabaseAndUnexpectedTriggerCannotPassAsVersion26() {
        val expected = setOf(obj("CREATE TABLE work(id INTEGER PRIMARY KEY)"))
        assertThrows(IllegalArgumentException::class.java) { requireBackupSchema(expected, emptySet()) }
        assertThrows(IllegalArgumentException::class.java) { requireBackupSchema(expected, expected + obj("CREATE TRIGGER extra AFTER UPDATE ON work BEGIN DELETE FROM work; END", "trigger", "extra")) }
        assertThrows(IllegalArgumentException::class.java) { requireBackupSchema(expected, setOf(obj("CREATE TABLE work(id TEXT PRIMARY KEY)"))) }
        requireBackupSchema(expected, expected)
    }
}
