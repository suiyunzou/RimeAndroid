/* SPDX-License-Identifier: GPL-3.0-or-later */
package com.liyu.data.db

import android.content.ContentValues
import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/** Exercises the historical v4 SQL against Room's actual v5 validation in an isolated database. */
@RunWith(AndroidJUnit4::class)
class ClipboardMigrationDeviceTest {
    @Test
    fun versionFourRowsPinsAndAutoincrementSurviveImageMetadataMigration() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "clipboard-migration-test-${UUID.randomUUID()}.db"
        val expected = listOf(
            DatabaseBean(id = 3, text = "旧记录 👨‍👩‍👧‍👦  \n第二行", time = 1_600_000_000_003L),
            DatabaseBean(
                id = 37, text = "保留 格式 & text", html = "<p>保留 <b>格式</b> &amp; text</p>",
                type = DatabaseBean.BeanType.HTML, time = 1_500_000_000_037L, pinned = true,
            ),
            DatabaseBean(id = 91, text = "  空格\t和 '引号'  ", time = 1_700_000_000_091L),
        )
        var migrated: Database? = null
        try {
            context.openOrCreateDatabase(name, Context.MODE_PRIVATE, null).use { legacy ->
                // Matches app/schemas/com.liyu.data.db.Database/4.json.
                legacy.execSQL(
                    """CREATE TABLE t_data (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        text TEXT, html TEXT, type INTEGER NOT NULL,
                        time INTEGER NOT NULL, pinned INTEGER NOT NULL
                    )""".trimIndent(),
                )
                legacy.execSQL("CREATE TABLE room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                legacy.execSQL(
                    "INSERT INTO room_master_table (id, identity_hash) VALUES(42, '8ed6e54f12922c499c5bcf0e1c2bdea7')",
                )
                expected.forEach { bean ->
                    val values = ContentValues().apply {
                        put("id", bean.id)
                        put("text", bean.text)
                        put("html", bean.html)
                        put("type", bean.type.ordinal)
                        put("time", bean.time)
                        put("pinned", if (bean.pinned) 1 else 0)
                    }
                    assertEquals(bean.id.toLong(), legacy.insertOrThrow("t_data", null, values))
                }
                legacy.version = 4
            }

            val database = Room.databaseBuilder(context, Database::class.java, name)
                .addMigrations(Database.MIGRATION_4_5)
                .build()
            migrated = database
            val dao = database.databaseDao()
            val actual = dao.historySnapshot()
            assertEquals("migration must not remove, duplicate or rewrite existing records", expected.sortedBy { it.id }, actual.sortedBy { it.id })
            assertEquals("the old pin must retain priority", 37, actual.first().id)
            actual.forEach { bean ->
                assertNull(bean.imagePath)
                assertNull(bean.imageName)
                assertNull(bean.imageMime)
                assertNull(bean.imageWidth)
                assertNull(bean.imageHeight)
                assertNull(bean.imageBytes)
                assertNull(bean.imageHash)
            }
            database.openHelper.writableDatabase.query("PRAGMA user_version").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(5, cursor.getInt(0))
            }

            val image = DatabaseBean(
                type = DatabaseBean.BeanType.IMAGE, imagePath = "${"0".repeat(64)}.png",
                imageName = "迁移后图片.png", imageMime = "image/png", imageWidth = 12,
                imageHeight = 34, imageBytes = 56, imageHash = "0".repeat(64),
            )
            val rowId = dao.insert(image)
            assertTrue("existing SQLite autoincrement sequence must survive", rowId > 91)
            val stored = requireNotNull(dao.get(rowId))
            assertEquals(image.copy(id = stored.id), stored)
            assertNull("image records must not turn a URI into pasteable text", stored.text)
            assertEquals(4, dao.itemCount())
        } finally {
            migrated?.close()
            // The generated name is independent from clipboard.db and collection.db.
            context.deleteDatabase(name)
        }
    }
}
