package com.memora.app.data.local

import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The immutable exported v3 fixture is materialized using framework SQLite, then opened
 * through the actual generated Room database with the production migration list.
 * Room itself validates the upgraded entity schema. No destructive fallback, no mocked DB.
 * Avoids the incompatible serializer inside MigrationTestHelper on the test classpath.
 */
@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun createLegacy(name: String, version: Int, seed: (SupportSQLiteDatabase)->Unit) {
        context.deleteDatabase(name)
        val schema = instrumentation.context.assets.open("com.memora.app.data.local.AppDatabase/3.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        assertEquals(3,schema.getInt("version"))
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context).name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(version) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        val entities=schema.getJSONArray("entities")
                        for(i in 0 until entities.length()) {
                            val entity=entities.getJSONObject(i)
                            val table=entity.getString("tableName")
                            db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}",table))
                            val indexes=entity.optJSONArray("indices")
                            if(indexes!=null) for(j in 0 until indexes.length()) {
                                db.execSQL(indexes.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}",table))
                            }
                        }
                        val setup=schema.getJSONArray("setupQueries")
                        for(i in 0 until setup.length()) db.execSQL(setup.getString(i))
                        db.execSQL("""INSERT INTO notes
                            (id,type,title,contentHtml,plainText,createdAt,updatedAt,wordCount,blocksJson,hasImages,hasAudio)
                            VALUES ('legacy-1','LONG','Legacy note','<p>Original</p>','Original',1000,1000,1,'',0,0)""")
                        if(version>3) {
                            for(migration in AppDatabase.ALL_MIGRATIONS.filter { it.startVersion>=3 && it.endVersion<=version }) {
                                migration.migrate(db)
                            }
                        }
                        seed(db)
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase,oldVersion:Int,newVersion:Int) {
                        error("Fixture unexpectedly required an upgrade")
                    }
                }).build()
        )
        try { assertEquals(version,helper.writableDatabase.version) }
        finally { helper.close() }
    }

    private fun withMigrated(name:String,version:Int,seed:(SupportSQLiteDatabase)->Unit={},assertions:(SupportSQLiteDatabase)->Unit) {
        try {
            createLegacy(name,version,seed)
            val room=Room.databaseBuilder(context,AppDatabase::class.java,name)
                .addMigrations(*AppDatabase.ALL_MIGRATIONS).build()
            try {
                // Opening invokes real Room-generated onValidateSchema and updates identity hash.
                val db=room.openHelper.writableDatabase
                assertEquals(11,db.version)
                db.query("PRAGMA integrity_check").use { c ->
                    assertTrue(c.moveToFirst());assertEquals("ok",c.getString(0))
                }
                assertions(db)
            } finally {room.close()}
            // Check persisted data can reopen using the final Room identity.
            val reopened=Room.databaseBuilder(context,AppDatabase::class.java,name)
                .addMigrations(*AppDatabase.ALL_MIGRATIONS).build()
            try {assertEquals(11,reopened.openHelper.writableDatabase.version)}
            finally {reopened.close()}
        } finally {context.deleteDatabase(name)}
    }

    @Test fun upgradeThreeToElevenPreservesLegacyNoteAndIndexesSearch() {
        withMigrated("memora-test-migrate-3-11",3) { db ->
            db.query("SELECT title,plainText,mood,hashtagsJson FROM notes WHERE id='legacy-1'").use { c ->
                assertTrue(c.moveToFirst());assertEquals("Legacy note",c.getString(0))
                assertEquals("Original",c.getString(1));assertTrue(c.isNull(2));assertEquals("[]",c.getString(3))
            }
            db.query("SELECT noteId FROM notes_fts WHERE notes_fts MATCH 'Original'").use { c ->
                assertTrue("Existing note must be FTS indexed",c.moveToFirst());assertEquals("legacy-1",c.getString(0))
            }
            db.execSQL("UPDATE notes SET plainText='Updated content' WHERE id='legacy-1'")
            db.query("SELECT noteId FROM notes_fts WHERE notes_fts MATCH 'Updated'").use { c ->
                assertTrue("FTS UPDATE trigger must work",c.moveToFirst())
            }
            db.execSQL("INSERT INTO memory_tree_recall (id,sourceKey,currentKey,scheduledAt,deliveredAt,state) VALUES ('test','NOTE:legacy-1','NOTE:legacy-1',1000,1000,'PENDING')")
            db.execSQL("DELETE FROM notes WHERE id='legacy-1'")
            db.query("SELECT COUNT(*) FROM memory_tree_recall").use { c ->
                assertTrue(c.moveToFirst());assertEquals(0,c.getInt(0))
            }
            db.query("SELECT noteId FROM notes_fts WHERE notes_fts MATCH 'Updated'").use { c ->
                assertTrue("FTS DELETE trigger must work",!c.moveToFirst())
            }
        }
    }

    @Test fun upgradeTenToElevenPreservesLegacyRecallsAndDeduplicatesPending() {
        withMigrated("memora-test-migrate-10-11",10,seed={db->
            db.execSQL("""INSERT INTO memory_recall_events(id,dayKey,noteId,scheduledAt,state,deliveredAt) VALUES
                ('read','2026-11-01','legacy-1',1100,'READ',1200),
                ('first','2026-11-02','legacy-1',1300,'DELIVERED',1400),
                ('second','2026-11-03','legacy-1',1500,'DELIVERED',1600),
                ('plan','2026-11-04','legacy-1',1700,'PLANNED',NULL)""")
        }) { db ->
            db.query("SELECT id,state,currentKey,completedAt FROM memory_tree_recall ORDER BY scheduledAt").use {c->
                assertTrue(c.moveToFirst());assertEquals("read",c.getString(0));assertEquals("RETURNED",c.getString(1))
                assertTrue(c.isNull(2));assertTrue(c.isNull(3))
                assertTrue(c.moveToNext());assertEquals("first",c.getString(0));assertEquals("PENDING",c.getString(1))
                assertEquals("NOTE:legacy-1",c.getString(2));assertTrue(!c.moveToNext())
            }
            db.query("SELECT COUNT(*) FROM memory_recall_events").use {c->assertTrue(c.moveToFirst());assertEquals(4,c.getInt(0))}
            db.query("SELECT plainText FROM notes WHERE id='legacy-1'").use {c->assertTrue(c.moveToFirst());assertEquals("Original",c.getString(0))}
            db.execSQL("DELETE FROM notes WHERE id='legacy-1'")
            for(table in listOf("memory_tree_recall","memory_recall_events")) {
                db.query("SELECT COUNT(*) FROM "+table).use {c->assertTrue(c.moveToFirst());assertEquals(0,c.getInt(0))}
            }
        }
    }
}
